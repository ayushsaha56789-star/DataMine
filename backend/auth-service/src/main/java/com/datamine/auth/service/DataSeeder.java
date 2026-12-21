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
 * On every start: creates missing system roles, gives ADMIN any new permission and gives the other system roles of
 * earlier installs the permissions a release added to their defaults (once). On the first start (no users):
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
                                upgrade(existing);
                            },
                            () -> {
                                Role role =
                                        new Role(def.name(), def.description(), def.color(), true, def.permissions());
                                role.setDefaultsVersion(SystemRoles.DEFAULTS_VERSION);
                                roles.save(role);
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
            boolean builtIn = AuthProperties.DEFAULT_ADMIN_PASSWORD.equals(properties.adminPassword());
            if (builtIn) user.requirePasswordChange();
            users.save(user);
            if (builtIn) {
                log.warn("Created the first user 'admin' with the built-in password: it must be changed at the first"
                        + " sign-in. Set DATAMINE_ADMIN_PASSWORD before the first start to choose it yourself.");
            } else {
                log.info("Created the first user 'admin' with the password DATAMINE_ADMIN_PASSWORD gives.");
            }
        }
    }

    /** Gives a system role of an earlier install the permissions later releases added to its defaults, once. */
    private static void upgrade(Role role) {
        int from = role.getDefaultsVersion() == null ? 1 : role.getDefaultsVersion();
        if (from >= SystemRoles.DEFAULTS_VERSION) return;
        for (SystemRoles.Upgrade u : SystemRoles.UPGRADES) {
            if (u.version() > from && u.role().equals(role.getName()) && role.addPermissions(u.permissions())) {
                log.info("System role {} now also has {}", role.getName(), u.permissions());
            }
        }
        role.setDefaultsVersion(SystemRoles.DEFAULTS_VERSION);
    }
}
