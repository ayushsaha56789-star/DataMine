package com.datamine.connection.dto;

import com.datamine.connection.domain.QueryOutcome;
import com.datamine.connection.domain.QueryRun;
import com.datamine.connection.domain.SavedQuery;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.List;

/** Requests and responses of the SQL workspace ({@code /api/connections/{id}/query}, {@code /api/queries}). */
public final class QueryDtos {

    private QueryDtos() {}

    /**
     * A query to run.
     *
     * @param schema  the schema unqualified names refer to (PostgreSQL, Oracle and Db2; SQL Server uses the user's
     *                default schema)
     * @param maxRows the most rows to return (default 1,000; at most the service's limit, 10,000)
     * @param runId   an id the caller chooses, to stop the query with {@code POST /api/queries/running/{runId}/stop}
     */
    public record QueryRequest(
            @NotBlank(message = "Type a query to run") String sql,

            @Size(max = 128, message = "Use at most 128 characters")
            String schema,

            @Min(value = 1, message = "Ask for at least 1 row")
            Integer maxRows,

            @Pattern(regexp = "[A-Za-z0-9-]{8,64}", message = "Use 8 to 64 letters, digits or dashes")
            String runId) {}

    /**
     * A column of a result.
     *
     * @param type    the database's type name, as the driver reports it
     * @param kind    the canonical kind ({@code INTEGER}, {@code DECIMAL}, {@code VARCHAR}, {@code TIMESTAMP}, ...)
     * @param numeric numbers: shown right-aligned
     */
    public record QueryColumn(String name, String type, String kind, boolean numeric) {}

    /**
     * The rows a query returned. Values are JSON scalars: numbers that JavaScript cannot hold exactly come as
     * text, long text is cut after 1,000 characters and binary values are described by their size.
     *
     * @param truncated   there are more rows than returned
     * @param rowLimit    the row limit that applied
     * @param sizeLimited the rows stopped early because the result grew too large to send
     */
    public record QueryResult(
            List<QueryColumn> columns,
            List<List<Object>> rows,
            int rowCount,
            boolean truncated,
            int rowLimit,
            boolean sizeLimited,
            long durationMs) {}

    public record HistoryEntry(
            Long id,
            String connectionId,
            String connectionName,
            String schema,
            String sql,
            QueryOutcome outcome,
            String message,
            Integer rowCount,
            boolean truncated,
            Long durationMs,
            Instant ranAt) {

        public static HistoryEntry from(QueryRun r) {
            return new HistoryEntry(
                    r.getId(),
                    r.getConnectionId(),
                    r.getConnectionName(),
                    r.getSchema(),
                    r.getSql(),
                    r.getOutcome(),
                    r.getMessage(),
                    r.getRowCount(),
                    r.isTruncated(),
                    r.getDurationMs(),
                    r.getRanAt());
        }
    }

    public record SavedQueryRequest(
            @NotBlank(message = "Give the query a name") @Size(max = 100, message = "Use at most 100 characters")
            String name,

            @Size(max = 500, message = "Use at most 500 characters")
            String description,

            @NotBlank(message = "The query is empty") String sql,

            @Size(max = 36, message = "Use at most 36 characters")
            String connectionId,

            @Size(max = 128, message = "Use at most 128 characters")
            String schema,

            boolean shared) {}

    /**
     * A saved query as one person sees it.
     *
     * @param connectionName null when the connection was deleted
     * @param mine           the person owns it and may change or delete it
     */
    public record SavedQueryView(
            Long id,
            String name,
            String description,
            String sql,
            String connectionId,
            String connectionName,
            String schema,
            boolean shared,
            String owner,
            boolean mine,
            Instant createdAt,
            Instant updatedAt) {

        public static SavedQueryView from(SavedQuery q, String connectionName, String viewer) {
            return new SavedQueryView(
                    q.getId(),
                    q.getName(),
                    q.getDescription(),
                    q.getSql(),
                    q.getConnectionId(),
                    connectionName,
                    q.getSchema(),
                    q.isShared(),
                    q.getOwner(),
                    q.getOwner().equals(viewer),
                    q.getCreatedAt(),
                    q.getUpdatedAt());
        }
    }
}
