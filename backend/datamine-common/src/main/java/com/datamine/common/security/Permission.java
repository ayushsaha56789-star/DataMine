package com.datamine.common.security;

/**
 * Everything a role can be allowed to do. The enum name is the code stored in roles, put into JWTs and checked
 * with {@code @PreAuthorize("hasAuthority('CODE')")}.
 */
public enum Permission {
    DASHBOARD_VIEW("Dashboard", "View dashboard", "See the dashboard and summary statistics"),

    CONNECTION_READ("Connections", "View connections", "List and view connection profiles"),
    CONNECTION_WRITE("Connections", "Manage connections", "Create, edit, delete and test connection profiles"),
    CONNECTION_USE(
            "Connections",
            "Use connections",
            "Browse metadata and data, use a connection in schema sync and migrations"),
    QUERY_RUN(
            "Connections",
            "Run queries",
            "Run read-only SQL on a connection in the SQL workspace (with Use connections)"),

    SCHEMA_READ("Schema", "View schema sync", "View type mappings, generate sync plans and view history"),
    SCHEMA_SYNC("Schema", "Apply schema sync", "Apply DDL to a target and manage custom type-mapping rules"),

    MIGRATION_READ("Migrations", "View migrations", "View migration jobs, progress and logs"),
    MIGRATION_RUN("Migrations", "Run migrations", "Create, start, stop, restart and delete migration jobs"),

    USER_MANAGE("Administration", "Manage users", "Create, edit, disable and delete users"),
    ROLE_MANAGE("Administration", "Manage roles", "Create, edit and delete roles and their permissions"),
    AUDIT_READ("Administration", "Read audit trail", "Read the audit trail of every service"),
    SYSTEM_MONITOR("Administration", "Monitor system", "See the health of every microservice"),
    INTEGRATION_MANAGE(
            "Administration",
            "Manage integrations",
            "Create, edit, test and delete webhooks, and read their delivery log");

    private final String group;
    private final String label;
    private final String description;

    Permission(String group, String label, String description) {
        this.group = group;
        this.label = label;
        this.description = description;
    }

    public String group() {
        return group;
    }

    public String label() {
        return label;
    }

    public String description() {
        return description;
    }
}
