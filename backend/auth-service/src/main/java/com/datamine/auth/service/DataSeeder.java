package com.datamine.auth.service;

import com.datamine.auth.config.AuthProperties;
import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.repository.RoleRepository;
import com.datamine.auth.repository.UserRepository;
import com.datamine.common.security.Permission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumSet;

/**
 * On every start: creates missing system roles and gives ADMIN any new permission. On the first start (no users):
 * creates the {@code admin} user.
 */
@Component
public class DataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final RoleRepository roles;
    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final AuthProperties properties;

    public DataSeeder(
            RoleRepository roles, UserRepository users, PasswordEncoder passwordEncoder, AuthProperties properties) {
        this.roles = roles;
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        for (SystemRoles.Definition def : SystemRoles.ALL) {
            roles.findByName(def.name())
                    .ifPresentOrElse(
                            existing -> {
                                if (SystemRoles.ADMIN.equals(def.name())) {
                                    existing.replacePermissions(EnumSet.allOf(Permission.class));
                                }
                            },
                            () -> {
                                roles.save(
                                        new Role(def.name(), def.description(), def.color(), true, def.permissions()));
                                log.info("Created system role {}", def.name());
                            });
        }
        if (users.count() == 0) {
            Role admin = roles.findByName(SystemRoles.ADMIN).orElseThrow();
            UserAccount user = new UserAccount(
                    "admin",
                    passwordEncoder.encode(properties.adminPassword()),
                    "Platform Admin",
                    "admin@datamine.local");
            user.replaceRoles(java.util.List.of(admin));
            users.save(user);
            log.warn("Created the first user 'admin'. Change its password after signing in.");
        }
    }
}
