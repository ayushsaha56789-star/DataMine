package com.datamine.auth.service;

import com.datamine.auth.domain.Role;
import com.datamine.auth.dto.RoleDtos.PermissionDto;
import com.datamine.auth.dto.RoleDtos.RoleDto;
import com.datamine.auth.dto.RoleDtos.RoleRequest;
import com.datamine.auth.repository.RoleRepository;
import com.datamine.auth.repository.UserRepository;
import com.datamine.common.audit.AuditLogger;
import com.datamine.common.security.Permission;
import com.datamine.common.web.ApiException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Roles and their permissions. System roles keep their names; ADMIN always keeps every permission. */
@Service
public class RoleService {

    private static final Pattern NAME = Pattern.compile("[A-Z][A-Z0-9_]{1,39}");

    private final RoleRepository roles;
    private final UserRepository users;
    private final AuditLogger audit;

    public RoleService(RoleRepository roles, UserRepository users, AuditLogger audit) {
        this.roles = roles;
        this.users = users;
        this.audit = audit;
    }

    public List<PermissionDto> permissions() {
        return Arrays.stream(Permission.values()).map(PermissionDto::from).toList();
    }

    @Transactional(readOnly = true)
    public List<RoleDto> list() {
        return roles.findAll().stream()
                .sorted(Comparator.comparing(Role::isSystem).reversed().thenComparing(Role::getName))
                .map(this::toDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public RoleDto get(Long id) {
        return toDto(find(id));
    }

    @Transactional
    public RoleDto create(RoleRequest request) {
        String name = normalizeName(request.name());
        if (roles.existsByName(name)) throw ApiException.conflict("A role named " + name + " already exists");
        Role role =
                new Role(name, trimToNull(request.description()), request.color(), false, parse(request.permissions()));
        roles.saveAndFlush(role);
        audit.success("ROLE_CREATE", name, describe(role));
        return toDto(role);
    }

    @Transactional
    public RoleDto update(Long id, RoleRequest request) {
        Role role = find(id);
        String name = normalizeName(request.name());
        if (role.isSystem() && !role.getName().equals(name)) {
            throw ApiException.badRequest("System roles cannot be renamed");
        }
        if (!role.getName().equals(name) && roles.existsByName(name)) {
            throw ApiException.conflict("A role named " + name + " already exists");
        }
        String nameBefore = role.getName();
        Set<Permission> permissionsBefore = Set.copyOf(role.getPermissions());
        role.setName(name);
        role.setDescription(trimToNull(request.description()));
        role.setColor(request.color());
        role.replacePermissions(
                SystemRoles.ADMIN.equals(role.getName())
                        ? EnumSet.allOf(Permission.class)
                        : parse(request.permissions()));
        roles.saveAndFlush(role);
        // the role's users get tokens with the new permissions (and name): the ones they have stop working
        if (!nameBefore.equals(name) || !permissionsBefore.equals(Set.copyOf(role.getPermissions()))) {
            users.raiseTokenVersionOfRole(role.getId());
        }
        audit.success("ROLE_UPDATE", name, describe(role));
        return toDto(role);
    }

    @Transactional
    public void delete(Long id) {
        Role role = find(id);
        if (role.isSystem()) throw ApiException.conflict("System roles cannot be deleted");
        long assigned = users.countByRolesId(id);
        if (assigned > 0) {
            throw ApiException.conflict("Role " + role.getName() + " is still assigned to " + assigned
                    + (assigned == 1 ? " user" : " users"));
        }
        roles.delete(role);
        audit.success("ROLE_DELETE", role.getName(), null);
    }

    private Role find(Long id) {
        return roles.findById(id).orElseThrow(() -> ApiException.notFound("Role", id));
    }

    private RoleDto toDto(Role role) {
        return RoleDto.from(role, users.countByRolesId(role.getId()));
    }

    private static Set<Permission> parse(List<String> codes) {
        Set<Permission> result = EnumSet.noneOf(Permission.class);
        if (codes == null) return result;
        for (String code : codes) {
            try {
                result.add(Permission.valueOf(code.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException | NullPointerException ex) {
                throw ApiException.badRequest("Unknown permission: " + code);
            }
        }
        return result;
    }

    private static String normalizeName(String name) {
        String n = name == null ? "" : name.trim().toUpperCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
        if (!NAME.matcher(n).matches()) {
            throw ApiException.badRequest(
                    "Role name must be 2 to 40 characters: letters, digits and underscores, starting with a letter");
        }
        return n;
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String describe(Role role) {
        return role.getPermissions().size() + " permissions";
    }
}
