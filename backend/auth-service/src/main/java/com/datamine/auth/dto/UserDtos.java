package com.datamine.auth.dto;

import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/** Request and response bodies of {@code /api/users}. */
public final class UserDtos {

    private UserDtos() {}

    public record RoleRef(Long id, String name, String color) {

        public static RoleRef from(Role role) {
            return new RoleRef(role.getId(), role.getName(), role.getColor());
        }
    }

    /**
     * @param mustChangePassword the password is one someone else chose: the user must choose their own at the next
     *                           sign-in
     * @param slowedSignIns      addresses from which signing in as this user waits after wrong passwords (a new
     *                           password set by an administrator clears them)
     * @param activeSessions     where the user is signed in now
     */
    public record UserDto(
            Long id,
            String username,
            String fullName,
            String email,
            boolean enabled,
            boolean mustChangePassword,
            int slowedSignIns,
            List<RoleRef> roles,
            Instant createdAt,
            Instant lastLoginAt,
            long activeSessions) {

        public static UserDto from(UserAccount user, int slowedSignIns, long activeSessions) {
            return new UserDto(
                    user.getId(),
                    user.getUsername(),
                    user.getFullName(),
                    user.getEmail(),
                    user.isEnabled(),
                    user.isMustChangePassword(),
                    slowedSignIns,
                    user.getRoles().stream()
                            .sorted(Comparator.comparing(Role::getName))
                            .map(RoleRef::from)
                            .toList(),
                    user.getCreatedAt(),
                    user.getLastLoginAt(),
                    activeSessions);
        }
    }

    public record CreateUserRequest(
            @NotBlank @Size(max = 50) String username,
            @NotBlank @Size(max = 100) String fullName,
            @Email @Size(max = 254) String email,
            @NotBlank @Size(max = 128) String password,
            List<Long> roleIds,
            Boolean enabled) {}

    public record UpdateUserRequest(
            @NotBlank @Size(max = 100) String fullName,
            @Email @Size(max = 254) String email,
            List<Long> roleIds,
            Boolean enabled) {}

    public record ResetPasswordRequest(
            @NotBlank @Size(max = 128) String newPassword) {}
}
