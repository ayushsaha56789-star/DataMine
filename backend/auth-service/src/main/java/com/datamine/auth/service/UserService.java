package com.datamine.auth.service;

import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;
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
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
    private final AuditLogger audit;
    private final Clock clock;

    public UserService(
            UserRepository users,
            RoleRepository roles,
            PasswordEncoder passwordEncoder,
            AuditLogger audit,
            Clock clock) {
        this.users = users;
        this.roles = roles;
        this.passwordEncoder = passwordEncoder;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public PageResponse<UserDto> list(String search, Integer page, Integer size) {
        Pageable pageable = PageResponse.request(page, size, Sort.by("username"));
        Page<UserAccount> result = search == null || search.isBlank()
                ? users.findAll(pageable)
                : users.search("%" + search.trim().toLowerCase(Locale.ROOT) + "%", pageable);
        return PageResponse.of(result, this::toDto);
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
        users.saveAndFlush(user);
        audit.success("USER_CREATE", username, "Roles: " + roleNames(user));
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

        user.setFullName(request.fullName().trim());
        user.setEmail(AuthService.blankToNull(request.email()));
        user.setEnabled(enabled);
        user.replaceRoles(newRoles);
        users.saveAndFlush(user);
        audit.success(
                "USER_UPDATE", user.getUsername(), (enabled ? "Enabled" : "Disabled") + "; roles: " + roleNames(user));
        return toDto(user);
    }

    @Transactional
    public void resetPassword(Long id, ResetPasswordRequest request) {
        UserAccount user = find(id);
        PasswordPolicy.check(request.newPassword());
        user.changePassword(passwordEncoder.encode(request.newPassword()), clock.instant());
        audit.success("USER_PASSWORD_RESET", user.getUsername(), "Password reset and account unlocked");
    }

    @Transactional
    public void delete(Long id) {
        UserAccount user = find(id);
        if (isCurrentUser(user)) throw ApiException.conflict("You cannot delete your own account");
        guardLastAdmin(user, false);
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
        return UserDto.from(user, clock.instant());
    }

    private static String roleNames(UserAccount user) {
        String names = user.getRoles().stream().map(Role::getName).sorted().collect(Collectors.joining(", "));
        return names.isEmpty() ? "none" : names;
    }
}
