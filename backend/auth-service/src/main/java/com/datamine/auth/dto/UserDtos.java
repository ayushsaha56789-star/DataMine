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
     * @param locked         true while the account is locked after too many wrong passwords (a password reset unlocks
     *                       it)
     * @param activeSessions where the user is signed in now
     */
    public record UserDto(
            Long id,
            String username,
            String fullName,
            String email,
            boolean enabled,
            boolean locked,
            List<RoleRef> roles,
            Instant createdAt,
            Instant lastLoginAt,
            long activeSessions) {

        public static UserDto from(UserAccount user, Instant now, long activeSessions) {
            return new UserDto(
                    user.getId(),
                    user.getUsername(),
                    user.getFullName(),
                    user.getEmail(),
                    user.isEnabled(),
                    user.isLocked(now),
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
