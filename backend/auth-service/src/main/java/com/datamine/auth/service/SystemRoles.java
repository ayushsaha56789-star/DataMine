package com.datamine.auth.service;

import static com.datamine.common.security.Permission.*;

import com.datamine.common.security.Permission;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * The roles created on first start. ADMIN always holds every permission, including ones added later. When a
 * release adds a permission to another role's defaults, an {@link Upgrade} gives it to that role in earlier
 * installs, once: an administrator can take it away again and it stays away.
 */
public final class SystemRoles {

    public static final String ADMIN = "ADMIN";

    public record Definition(String name, String description, String color, Set<Permission> permissions) {}

    /** Permissions a release added to a system role's defaults; {@code version} counts these changes. */
    public record Upgrade(int version, String role, Set<Permission> permissions) {}

    /** 2: release 1.1 lets data engineers run queries in the SQL workspace. */
    public static final List<Upgrade> UPGRADES = List.of(new Upgrade(2, "DATA_ENGINEER", EnumSet.of(QUERY_RUN)));

    /** The defaults version of roles created now; roles of earlier installs have none (version 1). */
    public static final int DEFAULTS_VERSION =
            UPGRADES.stream().mapToInt(Upgrade::version).max().orElse(1);

    public static final List<Definition> ALL = List.of(
            new Definition(ADMIN, "Full access to everything", "#a78bfa", EnumSet.allOf(Permission.class)),
            new Definition(
                    "DATA_ENGINEER",
                    "Manages connections, applies schema sync and runs migrations",
                    "#22d3ee",
                    EnumSet.of(
                            DASHBOARD_VIEW,
                            CONNECTION_READ,
                            CONNECTION_WRITE,
                            CONNECTION_USE,
                            QUERY_RUN,
                            SCHEMA_READ,
                            SCHEMA_SYNC,
                            MIGRATION_READ,
                            MIGRATION_RUN)),
            new Definition(
                    "OPERATOR",
                    "Uses existing connections, views schema plans, runs and stops migrations",
                    "#fbbf24",
                    EnumSet.of(
                            DASHBOARD_VIEW,
                            CONNECTION_READ,
                            CONNECTION_USE,
                            SCHEMA_READ,
                            MIGRATION_READ,
                            MIGRATION_RUN)),
            new Definition(
                    "VIEWER",
                    "Read-only: dashboard, connections, schema plans and migration progress",
                    "#34d399",
                    EnumSet.of(DASHBOARD_VIEW, CONNECTION_READ, SCHEMA_READ, MIGRATION_READ)));

    private SystemRoles() {}
}
