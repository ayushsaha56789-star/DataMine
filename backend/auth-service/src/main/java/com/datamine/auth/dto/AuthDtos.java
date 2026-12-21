package com.datamine.auth.dto;

import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/** Request and response bodies of {@code /api/auth}. */
public final class AuthDtos {

    private AuthDtos() {}

    /**
     * A DataMine service asks for a token of {@code username} with {@code permissions} (internal, see
     * {@code /internal/auth/run-as}); {@code purpose} goes into the token and the audit trail.
     */
    public record RunAsRequest(String username, List<String> permissions, String purpose) {}

    public record RunAsGrant(String accessToken, long expiresIn, String username, List<String> permissions) {}

    public record LoginRequest(
            @NotBlank @Size(max = 50) String username,
            @NotBlank @Size(max = 128) String password) {}

    public record LoginResponse(String accessToken, String tokenType, long expiresIn, UserProfile user) {}

    public record UserProfile(
            Long id,
            String username,
            String fullName,
            String email,
            List<String> roles,
            List<String> permissions,
            String theme,
            String accent,
            Instant lastLoginAt,
            Instant createdAt,
            boolean mustChangePassword) {

        public static UserProfile from(UserAccount user) {
            return new UserProfile(
                    user.getId(),
                    user.getUsername(),
                    user.getFullName(),
                    user.getEmail(),
                    user.getRoles().stream().map(Role::getName).sorted().toList(),
                    user.permissions().stream()
                            .sorted(Comparator.naturalOrder())
                            .map(Enum::name)
                            .toList(),
                    user.getTheme(),
                    user.getAccent(),
                    user.getLastLoginAt(),
                    user.getCreatedAt(),
                    user.isMustChangePassword());
        }
    }

    public record ProfileUpdateRequest(
            @NotBlank @Size(max = 100) String fullName,
            @Email @Size(max = 254) String email,

            @Pattern(regexp = "dark|light|system", message = "must be dark, light or system")
            String theme,

            @Pattern(regexp = "[a-z0-9-]{1,30}", message = "must be a short lower-case key")
            String accent) {}

    public record ChangePasswordRequest(
            @NotBlank String currentPassword,
            @NotBlank @Size(max = 128) String newPassword) {}
}
