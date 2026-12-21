package com.datamine.auth.service;

import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.dto.SessionDtos.EndedSessions;
import com.datamine.auth.dto.UserDtos.CreateUserRequest;
import com.datamine.auth.dto.UserDtos.ResetPasswordRequest;
import com.datamine.auth.dto.UserDtos.UpdateUserRequest;
import com.datamine.auth.dto.UserDtos.UserDto;
import com.datamine.auth.repository.RoleRepository;
import com.datamine.auth.repository.UserRepository;
import com.datamine.common.audit.AuditLogger;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.common.web.PageResponse;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** User administration. At least one enabled user always keeps the ADMIN role. */
@Service
public class UserService {

    private static final Pattern USERNAME = Pattern.compile("[a-z0-9._-]{3,50}");

    private final UserRepository users;
    private final RoleRepository roles;
    private final PasswordEncoder passwordEncoder;
    private final SessionService sessions;
    private final PasswordHistoryService history;
    private final SignInThrottle throttle;
    private final AuditLogger audit;
    private final Clock clock;

    public UserService(
            UserRepository users,
            RoleRepository roles,
            PasswordEncoder passwordEncoder,
            SessionService sessions,
            PasswordHistoryService history,
            SignInThrottle throttle,
            AuditLogger audit,
            Clock clock) {
        this.users = users;
        this.roles = roles;
        this.passwordEncoder = passwordEncoder;
        this.sessions = sessions;
        this.history = history;
        this.throttle = throttle;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<UserDto> list(String search, Integer page, Integer size) {
        Pageable pageable = PageResponse.request(page, size, Sort.by("username"));
        Page<UserAccount> result = search == null || search.isBlank()
                ? users.findAll(pageable)
                : users.search("%" + search.trim().toLowerCase(Locale.ROOT) + "%", pageable);
        Map<Long, Long> active = sessions.activeCounts(
                result.getContent().stream().map(UserAccount::getId).toList());
        Map<String, Integer> slowed = throttle.slowedAddresses(
                result.getContent().stream().map(UserAccount::getUsername).toList());
        return PageResponse.of(
                result,
                u -> UserDto.from(u, slowed.getOrDefault(u.getUsername(), 0), active.getOrDefault(u.getId(), 0L)));
    }

    @Transactional(readOnly = true)
    public UserDto get(Long id) {
        return toDto(find(id));
    }

    @Transactional
    public UserDto create(CreateUserRequest request) {
        String username = AuthService.normalizeUsername(request.username());
        if (!USERNAME.matcher(username).matches()) {
            throw ApiException.badRequest(
                    "Username must be 3 to 50 characters: letters, digits, dot, dash or underscore");
        }
        if (users.existsByUsername(username)) {
            throw ApiException.conflict("Username '" + username + "' is already taken");
        }
        PasswordPolicy.check(request.password());
        UserAccount user = new UserAccount(
                username,
                passwordEncoder.encode(request.password()),
                request.fullName().trim(),
                AuthService.blankToNull(request.email()));
        user.setEnabled(request.enabled() == null || request.enabled());
        user.replaceRoles(resolveRoles(request.roleIds()));
        // the administrator knows this password: the user chooses their own at the first sign-in
        user.requirePasswordChange();
        users.saveAndFlush(user);
        // a name that was tried before the account existed starts again from nothing
        throttle.forget(username);
        audit.success("USER_CREATE", username, "Roles: " + roleNames(user) + "; must choose a new password");
        return toDto(user);
    }

    @Transactional
    public UserDto update(Long id, UpdateUserRequest request) {
        UserAccount user = find(id);
        boolean enabled = request.enabled() == null ? user.isEnabled() : request.enabled();
        Set<Role> newRoles = request.roleIds() == null ? Set.copyOf(user.getRoles()) : resolveRoles(request.roleIds());

        boolean self = isCurrentUser(user);
        if (self && !enabled) throw ApiException.conflict("You cannot disable your own account");
        boolean keepsAdmin =
                enabled && newRoles.stream().anyMatch(r -> r.getName().equals(SystemRoles.ADMIN));
        guardLastAdmin(user, keepsAdmin);

        boolean disabling = user.isEnabled() && !enabled;
        boolean rolesChange = !ids(newRoles).equals(ids(user.getRoles()));
        user.setFullName(request.fullName().trim());
        user.setEmail(AuthService.blankToNull(request.email()));
        user.setEnabled(enabled);
        user.replaceRoles(newRoles);
        // tokens already issued must not keep the old roles, nor work for a disabled account
        if (disabling || rolesChange) user.raiseTokenVersion();
        users.saveAndFlush(user);
        int ended = disabling ? sessions.endAll(user.getId()) : 0;
        audit.success(
                "USER_UPDATE",
                user.getUsername(),
                (enabled ? "Enabled" : "Disabled") + "; roles: " + roleNames(user)
                        + (ended > 0 ? "; signed out of " + sessionCount(ended) : ""));
        return toDto(user);
    }

    /**
     * Sets a new password for a user, which they must replace with their own at the next sign-in. Their sessions end,
     * and sign-in no longer waits after their wrong passwords anywhere. The password history is not checked: the
     * administrator must not learn which passwords the user had.
     */
    @Transactional
    public void resetPassword(Long id, ResetPasswordRequest request) {
        UserAccount user = find(id);
        PasswordPolicy.check(request.newPassword());
        Instant now = clock.instant();
        history.keepCurrent(user, now);
        user.setPasswordChosenByOthers(passwordEncoder.encode(request.newPassword()), now);
        user.raiseTokenVersion();
        int ended = sessions.endAll(user.getId());
        int slowed = throttle.forget(user.getUsername());
        audit.success(
                "USER_PASSWORD_RESET",
                user.getUsername(),
                "New password set; must choose their own at the next sign-in"
                        + (ended > 0 ? "; signed out of " + sessionCount(ended) : "")
                        + (slowed > 0 ? "; sign-in no longer waits at " + addressCount(slowed) : ""));
    }

    /** Signs a user out everywhere: their sessions end, and their tokens stop working at the gateway. */
    @Transactional
    public EndedSessions endSessions(Long id) {
        UserAccount user = find(id);
        int ended = sessions.endAll(user.getId());
        audit.success("USER_SESSIONS_END", user.getUsername(), sessionCount(ended));
        return new EndedSessions(ended);
    }

    @Transactional
    public void delete(Long id) {
        UserAccount user = find(id);
        if (isCurrentUser(user)) throw ApiException.conflict("You cannot delete your own account");
        guardLastAdmin(user, false);
        sessions.endAll(user.getId());
        users.delete(user);
        audit.success("USER_DELETE", user.getUsername(), null);
    }

    private void guardLastAdmin(UserAccount user, boolean staysEnabledAdmin) {
        boolean isEnabledAdmin = user.isEnabled() && user.hasRole(SystemRoles.ADMIN);
        if (isEnabledAdmin && !staysEnabledAdmin && users.countEnabledWithRole(SystemRoles.ADMIN) <= 1) {
            throw ApiException.conflict("At least one enabled user must keep the ADMIN role");
        }
    }

    private Set<Role> resolveRoles(List<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) return new LinkedHashSet<>();
        List<Long> ids = roleIds.stream().filter(Objects::nonNull).distinct().toList();
        List<Role> found = roles.findAllById(ids);
        if (found.size() != ids.size()) {
            List<Long> missing = new ArrayList<>(ids);
            missing.removeAll(found.stream().map(Role::getId).toList());
            throw ApiException.badRequest("Unknown role id(s): " + missing);
        }
        return new LinkedHashSet<>(found);
    }

    private boolean isCurrentUser(UserAccount user) {
        return CurrentUser.userId().map(id -> id.equals(user.getId())).orElse(false);
    }

    private UserAccount find(Long id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("User", id));
    }

    private UserDto toDto(UserAccount user) {
        Long active = sessions.activeCounts(List.of(user.getId())).getOrDefault(user.getId(), 0L);
        int slowed = throttle.slowedAddresses(List.of(user.getUsername())).getOrDefault(user.getUsername(), 0);
        return UserDto.from(user, slowed, active);
    }

    private static Set<Long> ids(Set<Role> roles) {
        return roles.stream().map(Role::getId).collect(Collectors.toSet());
    }

    private static String sessionCount(int n) {
        return n + (n == 1 ? " session" : " sessions");
    }

    private static String addressCount(int n) {
        return n + (n == 1 ? " address" : " addresses");
    }

    private static String roleNames(UserAccount user) {
        String names = user.getRoles().stream().map(Role::getName).sorted().collect(Collectors.joining(", "));
        return names.isEmpty() ? "none" : names;
    }
}
