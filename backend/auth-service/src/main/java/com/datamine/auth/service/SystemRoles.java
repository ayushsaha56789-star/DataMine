package com.datamine.auth.service;

import static com.datamine.common.security.Permission.*;

import com.datamine.common.security.Permission;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/** The roles created on first start. ADMIN always holds every permission, including ones added later. */
public final class SystemRoles {

    public static final String ADMIN = "ADMIN";

    public record Definition(String name, String description, String color, Set<Permission> permissions) {}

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
