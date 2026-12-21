package com.datamine.auth.service;

import com.datamine.auth.config.AuthProperties;
import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.dto.AuthDtos.ChangePasswordRequest;
import com.datamine.auth.dto.AuthDtos.LoginRequest;
import com.datamine.auth.dto.AuthDtos.ProfileUpdateRequest;
import com.datamine.auth.dto.AuthDtos.UserProfile;
import com.datamine.auth.repository.UserRepository;
import com.datamine.auth.web.ClientInfo;
import com.datamine.common.audit.AuditLogger;
import com.datamine.common.audit.AuditOutcome;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;

/** Sign-in and the signed-in user's own profile and password. */
@Service
public class AuthService {

    static final String LOGIN = "LOGIN";
    private static final String INVALID_CREDENTIALS = "Invalid username or password";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final SessionService sessions;
    private final AuthProperties properties;
    private final AuditLogger audit;
    private final Clock clock;
    /** Compared against when the user does not exist, so both cases take about the same time. */
    private final String dummyHash;

    public AuthService(
            UserRepository users,
            PasswordEncoder passwordEncoder,
            SessionService sessions,
            AuthProperties properties,
            AuditLogger audit,
            Clock clock) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.sessions = sessions;
        this.properties = properties;
        this.audit = audit;
        this.clock = clock;
        this.dummyHash = passwordEncoder.encode("dummy-password-for-timing");
    }

    /**
     * Signs in and starts a session. Failed attempts are saved too, so this transaction must not roll back on
     * {@link ApiException}.
     */
    @Transactional(noRollbackFor = ApiException.class)
    public SessionService.Issued login(LoginRequest request, ClientInfo client) {
        String username = normalizeUsername(request.username());
        Instant now = clock.instant();
        Optional<UserAccount> found = users.findByUsername(username);
        if (found.isEmpty()) {
            passwordEncoder.matches(request.password(), dummyHash);
            audit.record(username, LOGIN, username, "Unknown user", AuditOutcome.FAILURE);
            throw ApiException.unauthorized(INVALID_CREDENTIALS);
        }
        UserAccount user = found.get();
        if (user.isLocked(now)) {
            audit.record(username, LOGIN, username, "Account is locked", AuditOutcome.FAILURE);
            throw ApiException.unauthorized(lockedMessage(user, now));
        }
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            boolean lockedNow = user.registerFailedLogin(now, properties.maxFailedLogins(), properties.lockDuration());
            audit.record(
                    username,
                    LOGIN,
                    username,
                    lockedNow
                            ? "Wrong password; account locked for " + minutes(properties.lockDuration())
                            : "Wrong password",
                    AuditOutcome.FAILURE);
            throw ApiException.unauthorized(lockedNow ? lockedMessage(user, now) : INVALID_CREDENTIALS);
        }
        if (!user.isEnabled()) {
            audit.record(username, LOGIN, username, "Account is disabled", AuditOutcome.FAILURE);
            throw ApiException.unauthorized("This account is disabled. Ask an administrator to enable it.");
        }
        user.registerSuccessfulLogin(now);
        SessionService.Issued issued = sessions.start(user, client);
        audit.record(username, LOGIN, username, null, AuditOutcome.SUCCESS);
        return issued;
    }

    @Transactional(readOnly = true)
    public UserProfile me() {
        return UserProfile.from(currentAccount());
    }

    @Transactional
    public UserProfile updateMe(ProfileUpdateRequest request) {
        UserAccount user = currentAccount();
        user.setFullName(request.fullName().trim());
        user.setEmail(blankToNull(request.email()));
        if (request.theme() != null) user.setTheme(request.theme());
        if (request.accent() != null) user.setAccent(request.accent());
        return UserProfile.from(user);
    }

    @Transactional
    public void changePassword(ChangePasswordRequest request) {
        UserAccount user = currentAccount();
        if (!passwordEncoder.matches(request.currentPassword(), user.getPasswordHash())) {
            audit.failure("PASSWORD_CHANGE", user.getUsername(), "Current password was wrong");
            throw ApiException.badRequest("Current password is incorrect");
        }
        if (request.currentPassword().equals(request.newPassword())) {
            throw ApiException.badRequest("The new password must be different from the current one");
        }
        PasswordPolicy.check(request.newPassword());
        user.changePassword(passwordEncoder.encode(request.newPassword()), clock.instant());
        // the other sessions end; this one stays, and renews its token (the version rose)
        user.raiseTokenVersion();
        int ended = sessions.endAllBut(user.getId(), CurrentUser.sessionId().orElse(null));
        audit.success(
                "PASSWORD_CHANGE",
                user.getUsername(),
                ended == 0 ? null : "Signed out of " + ended + (ended == 1 ? " other session" : " other sessions"));
    }

    /** The account behind the token; a deleted or disabled account cannot keep using an old token here. */
    @Transactional(readOnly = true)
    public UserAccount currentAccount() {
        Long id = CurrentUser.userId().orElseThrow(() -> ApiException.unauthorized("Please sign in to continue"));
        UserAccount user = users.findById(id)
                .orElseThrow(() -> ApiException.unauthorized("Your account no longer exists. Please sign in again."));
        if (!user.isEnabled()) throw ApiException.unauthorized("This account is disabled");
        return user;
    }

    private String lockedMessage(UserAccount user, Instant now) {
        return "Too many failed sign-in attempts. Try again in " + minutes(Duration.between(now, user.getLockedUntil()))
                + ".";
    }

    private static String minutes(Duration duration) {
        long m = Math.max(1, (duration.toSeconds() + 59) / 60);
        return m + (m == 1 ? " minute" : " minutes");
    }

    static String normalizeUsername(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
