package com.datamine.auth.dto;

import com.datamine.auth.domain.Role;
import com.datamine.common.security.Permission;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/** Request and response bodies of {@code /api/roles} and {@code /api/permissions}. */
public final class RoleDtos {

    private RoleDtos() {}

    public record PermissionDto(String code, String group, String label, String description) {

        public static PermissionDto from(Permission p) {
            return new PermissionDto(p.name(), p.group(), p.label(), p.description());
        }
    }

    public record RoleDto(
            Long id,
            String name,
            String description,
            String color,
            boolean system,
            List<String> permissions,
            long userCount,
            Instant createdAt) {

        public static RoleDto from(Role role, long userCount) {
            return new RoleDto(
                    role.getId(),
                    role.getName(),
                    role.getDescription(),
                    role.getColor(),
                    role.isSystem(),
                    role.getPermissions().stream()
                            .sorted(Comparator.naturalOrder())
                            .map(Enum::name)
                            .toList(),
                    userCount,
                    role.getCreatedAt());
        }
    }

    public record RoleRequest(
            @NotBlank @Size(max = 40) String name,
            @Size(max = 255) String description,

            @Pattern(regexp = "#[0-9a-fA-F]{6}", message = "must be a colour like #22d3ee")
            String color,

            List<String> permissions) {}
}
