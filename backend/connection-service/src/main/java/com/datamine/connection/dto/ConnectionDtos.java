package com.datamine.connection.dto;

import com.datamine.connection.domain.Environment;
import com.datamine.connection.domain.TestStatus;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.jdbc.ConnectionTester;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/** Request and response bodies of {@code /api/connections}. */
public final class ConnectionDtos {

    private ConnectionDtos() {}

    /** Validation group for rules that apply when saving but not when testing a draft (e.g. the name). */
    public interface OnSave {}

    public record TypeInfo(
            DatabaseType type,
            String label,
            int defaultPort,
            String databaseLabel,
            String defaultDatabase,
            String defaultSchemaHint,
            String urlTemplate) {

        public static TypeInfo from(DatabaseType t) {
            return new TypeInfo(
                    t,
                    t.label(),
                    t.defaultPort(),
                    t.databaseLabel(),
                    t.defaultDatabase(),
                    t.defaultSchemaHint(),
                    t.urlTemplate());
        }
    }

    /**
     * Create, update or test body. On update a blank or missing {@code password} keeps the stored one, and a
     * driver property sent as {@code ********} keeps its stored value.
     */
    public record ConnectionRequest(
            @NotBlank(groups = OnSave.class, message = "Give the connection a name")
            @Size(max = 100, message = "Use at most 100 characters")
            String name,

            @NotNull(message = "Choose a database type") DatabaseType type,

            @Size(max = 255, message = "Use at most 255 characters")
            String host,

            @Min(value = 1, message = "Port must be between 1 and 65535")
            @Max(value = 65535, message = "Port must be between 1 and 65535")
            Integer port,

            @Size(max = 128, message = "Use at most 128 characters")
            String database,

            @NotBlank(message = "User name is required") @Size(max = 128, message = "Use at most 128 characters")
            String username,

            @Size(max = 1000, message = "Use at most 1000 characters")
            String password,

            @Size(max = 128, message = "Use at most 128 characters")
            String defaultSchema,

            Environment environment,
            Boolean ssl,

            @Pattern(regexp = "SERVICE_NAME|SID", message = "Use SERVICE_NAME or SID")
            String oracleConnectMode,

            @Size(max = 2000, message = "Use at most 2000 characters")
            String jdbcUrlOverride,

            @Size(max = 50, message = "Use at most 50 driver properties")
            Map<String, String> properties,

            @Size(max = 1000, message = "Use at most 1000 characters")
            String description,

            @Size(max = 20, message = "Use at most 20 tags") List<String> tags) {

        @Override
        public String toString() {
            return "ConnectionRequest[" + name + " " + type + " " + username + "@" + host + ":" + port + "/" + database
                    + ", password " + (password == null || password.isEmpty() ? "absent" : "set") + "]";
        }
    }

    public record ConnectionDto(
            String id,
            String name,
            DatabaseType type,
            String host,
            Integer port,
            String database,
            String username,
            boolean hasPassword,
            String defaultSchema,
            Environment environment,
            boolean ssl,
            String oracleConnectMode,
            String jdbcUrlOverride,
            String jdbcUrl,
            Map<String, String> properties,
            String description,
            List<String> tags,
            TestStatus lastTestStatus,
            String lastTestMessage,
            Instant lastTestedAt,
            String serverVersion,
            String createdBy,
            Instant createdAt,
            String updatedBy,
            Instant updatedAt) {}

    public record TestResult(
            boolean success,
            String message,
            long latencyMs,
            String databaseProduct,
            String databaseVersion,
            String driverVersion,
            String jdbcUrl) {

        public static TestResult from(ConnectionTester.Outcome o) {
            return new TestResult(
                    o.success(),
                    o.message(),
                    o.latencyMs(),
                    o.databaseProduct(),
                    o.databaseVersion(),
                    o.driverVersion(),
                    o.jdbcUrl());
        }
    }

    /** Every type and environment is present, with 0 when there is none. */
    public record ConnectionStats(
            long total,
            Map<DatabaseType, Long> byType,
            Map<Environment, Long> byEnvironment,
            long healthy,
            long failing,
            long untested) {}

    /**
     * Full credentials for another DataMine service ({@code GET /internal/connections/{id}}). Never sent to a
     * browser.
     */
    public record InternalConnection(
            String id,
            String name,
            DatabaseType type,
            String host,
            int port,
            String database,
            String username,
            String password,
            String defaultSchema,
            boolean ssl,
            String oracleConnectMode,
            String jdbcUrlOverride,
            Map<String, String> properties,
            String jdbcUrl) {

        @Override
        public String toString() {
            return "InternalConnection[" + id + " " + name + " " + type + "]";
        }
    }
}
