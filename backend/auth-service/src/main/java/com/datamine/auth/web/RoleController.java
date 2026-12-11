package com.datamine.auth.web;

import com.datamine.auth.dto.RoleDtos.PermissionDto;
import com.datamine.auth.dto.RoleDtos.RoleDto;
import com.datamine.auth.dto.RoleDtos.RoleRequest;
import com.datamine.auth.service.RoleService;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Roles and the permission catalogue. Reading needs ROLE_MANAGE or USER_MANAGE (to assign roles). */
@RestController
@RequestMapping("/api")
public class RoleController {

    private static final String CAN_READ = "hasAnyAuthority('ROLE_MANAGE', 'USER_MANAGE')";
    private static final String CAN_WRITE = "hasAuthority('ROLE_MANAGE')";

    private final RoleService roleService;

    public RoleController(RoleService roleService) {
        this.roleService = roleService;
    }

    @GetMapping("/permissions")
    @PreAuthorize(CAN_READ)
    public List<PermissionDto> permissions() {
        return roleService.permissions();
    }

    @GetMapping("/roles")
    @PreAuthorize(CAN_READ)
    public List<RoleDto> list() {
        return roleService.list();
    }

    @GetMapping("/roles/{id}")
    @PreAuthorize(CAN_READ)
    public RoleDto get(@PathVariable Long id) {
        return roleService.get(id);
    }

    @PostMapping("/roles")
    @PreAuthorize(CAN_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public RoleDto create(@Valid @RequestBody RoleRequest request) {
        return roleService.create(request);
    }

    @PutMapping("/roles/{id}")
    @PreAuthorize(CAN_WRITE)
    public RoleDto update(@PathVariable Long id, @Valid @RequestBody RoleRequest request) {
        return roleService.update(id, request);
    }

    @DeleteMapping("/roles/{id}")
    @PreAuthorize(CAN_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        roleService.delete(id);
    }
}
