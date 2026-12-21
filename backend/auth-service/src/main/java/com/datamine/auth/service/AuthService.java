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

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Sign-in and the signed-in user's own profile and password. */
@Service
public class AuthService {

    static final String LOGIN = "LOGIN";
    private static final String INVALID_CREDENTIALS = "Invalid username or password";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final SessionService sessions;
    private final SignInThrottle throttle;
    private final PasswordHistoryService history;
    private final AuditLogger audit;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final MeterRegistry meters;
    /** Compared against when the user does not exist, so both cases take about the same time. */
    private final String dummyHash;

    public AuthService(
            UserRepository users,
            PasswordEncoder passwordEncoder,
            SessionService sessions,
            SignInThrottle throttle,
            PasswordHistoryService history,
            AuditLogger audit,
            Clock clock,
            PlatformTransactionManager transactionManager,
            MeterRegistry meters) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.sessions = sessions;
        this.throttle = throttle;
        this.history = history;
        this.audit = audit;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
        this.meters = meters;
        this.dummyHash = passwordEncoder.encode("dummy-password-for-timing");
    }

    /**
     * Signs in and starts a session. The attempt is counted first ({@link SignInThrottle}), in a transaction of its
     * own; refused with 429 while this name must wait at this address. The password is checked outside a transaction,
     * so a wrong guess holds no database connection while it is audited (the audit trail has a transaction of its
     * own); only the session starts in one.
     */
    public SessionService.Issued login(LoginRequest request, ClientInfo client) {
        String username = normalizeUsername(request.username());
        Instant now = clock.instant();
        SignInThrottle.Attempt attempt;
        try {
            attempt = throttle.begin(username, client.address(), now);
        } catch (ApiException e) {
            if (e.status().value() == 429) failed("waiting");
            throw e;
        }
        Optional<UserAccount> found = users.findByUsername(username);
        boolean right = passwordEncoder.matches(
                request.password(), found.map(UserAccount::getPasswordHash).orElse(dummyHash));
        if (!right || found.isEmpty()) {
            audit.record(
                    username,
                    LOGIN,
                    username,
                    failure(found.isPresent() ? "Wrong password" : "Unknown user", attempt),
                    AuditOutcome.FAILURE);
            failed(found.isPresent() ? "wrong_password" : "unknown_user");
            throw ApiException.unauthorized(INVALID_CREDENTIALS);
        }
        throttle.succeeded(username, client.address());
        if (!found.get().isEnabled()) {
            audit.record(username, LOGIN, username, "Account is disabled", AuditOutcome.FAILURE);
            failed("disabled");
            throw disabled();
        }
        // everyone knows the built-in password: whoever still has it must choose their own first
        boolean builtIn = AuthProperties.DEFAULT_ADMIN_PASSWORD.equals(request.password());
        SessionService.Issued issued = transaction.execute(status -> {
            UserAccount user = users.findById(found.get().getId()).orElseThrow(AuthService::invalidCredentials);
            if (!user.isEnabled()) throw disabled();
            if (builtIn) user.requirePasswordChange();
            user.registerSuccessfulLogin(now);
            return sessions.start(user, client);
        });
        audit.record(
                username,
                LOGIN,
                username,
                issued.body().user().mustChangePassword() ? "Must choose a new password first" : null,
                AuditOutcome.SUCCESS);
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

    /**
     * The signed-in user chooses a new password. A wrong current password counts like a wrong one at sign-in
     * ({@link SignInThrottle}), so a token in the wrong hands cannot be used to guess the password. The new one must
     * meet the policy, and be none of the user's last few nor the built-in password.
     */
    public void changePassword(ChangePasswordRequest request, ClientInfo client) {
        UserAccount current = currentAccount();
        String username = current.getUsername();
        Instant now = clock.instant();
        SignInThrottle.Attempt attempt = throttle.begin(username, client.address(), now);
        if (!passwordEncoder.matches(request.currentPassword(), current.getPasswordHash())) {
            audit.failure("PASSWORD_CHANGE", username, failure("Current password was wrong", attempt));
            throw ApiException.invalid(Map.of("currentPassword", "Your current password is not this one"));
        }
        throttle.succeeded(username, client.address());
        if (request.currentPassword().equals(request.newPassword())) {
            throw ApiException.invalid(
                    Map.of("newPassword", "The new password must be different from the current one"));
        }
        PasswordPolicy.check(request.newPassword());
        if (AuthProperties.DEFAULT_ADMIN_PASSWORD.equals(request.newPassword())) {
            throw ApiException.invalid(Map.of(
                    "newPassword",
                    "This is DataMine's built-in password, which everyone can look up. Choose another."));
        }
        int ended = transaction.execute(status -> {
            UserAccount user = users.findById(current.getId())
                    .orElseThrow(
                            () -> ApiException.unauthorized("Your account no longer exists. Please sign in again."));
            history.refuseRecent(user, request.newPassword());
            history.keepCurrent(user, now);
            user.changePassword(passwordEncoder.encode(request.newPassword()), now);
            // the other sessions end; this one stays, and renews its token (the version rose)
            user.raiseTokenVersion();
            return sessions.endAllBut(user.getId(), CurrentUser.sessionId().orElse(null));
        });
        audit.success(
                "PASSWORD_CHANGE",
                username,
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

    /** For the audit trail: why, how many in a row from this address, and the wait it brought. */
    private static String failure(String reason, SignInThrottle.Attempt attempt) {
        if (attempt.inARow() <= 1) return reason;
        return reason + "; " + attempt.inARow() + " in a row from this address"
                + (attempt.nextWait().isZero() ? "" : "; the next attempt waits " + describe(attempt.nextWait()));
    }

    /** A wait for people to read, rounded up: "1 second", "40 seconds", "2 minutes". */
    static String describe(Duration wait) {
        long seconds = Math.max(1, (wait.toMillis() + 999) / 1000);
        if (seconds < 60) return seconds + (seconds == 1 ? " second" : " seconds");
        long minutes = (seconds + 59) / 60;
        return minutes + (minutes == 1 ? " minute" : " minutes");
    }

    /** For Prometheus: failed sign-ins by reason (never by user or address). */
    private void failed(String reason) {
        Counter.builder("datamine.sign.in.failures")
                .description("Sign-ins refused: wrong password, unknown user, disabled account, or still waiting")
                .tag("reason", reason)
                .register(meters)
                .increment();
    }

    private static ApiException disabled() {
        return ApiException.unauthorized("This account is disabled. Ask an administrator to enable it.");
    }

    private static ApiException invalidCredentials() {
        return ApiException.unauthorized(INVALID_CREDENTIALS);
    }

    static String normalizeUsername(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
