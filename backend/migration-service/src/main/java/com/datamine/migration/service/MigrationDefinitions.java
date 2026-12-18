package com.datamine.migration.service;

import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.web.ApiException;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.Watermarks;
import com.datamine.dialect.ddl.NameMapper;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.model.TableRef;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.migration.domain.LoadMode;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationOptions;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.dto.MigrationDtos.MigrationOptionsDto;
import com.datamine.migration.dto.MigrationDtos.MigrationRequest;
import com.datamine.migration.dto.MigrationDtos.TableSpec;

import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Checks a new migration against the real databases before it is saved, so mistakes show up at once instead of
 * when the job runs: schemas and tables exist, column settings and transforms are valid, filters are accepted by
 * the source, target names are unique. Errors come back as one 400 with an entry per field.
 */
@Component
public class MigrationDefinitions {

    private final JdbcSessions sessions;
    private final SpecJson json;

    public MigrationDefinitions(JdbcSessions sessions, SpecJson json) {
        this.sessions = sessions;
        this.json = json;
    }

    /** A ready, unsaved migration in DRAFT. */
    public Migration define(
            MigrationRequest request,
            ConnectionCredentials source,
            ConnectionCredentials target,
            String user,
            Instant now) {
        MigrationOptions options = (request.options() == null
                        ? new MigrationOptionsDto(
                                null, null, null, null, null, null, null, null, null, null, null, null)
                        : request.options())
                .toOptions();
        Dialect sourceDialect = Dialects.of(Credentials.type(source));
        Dialect targetDialect = Dialects.of(Credentials.type(target));
        NameMapper names = new NameMapper(targetDialect, options.getNameCase());
        Map<String, String> errors = new LinkedHashMap<>();

        String targetSchema;
        try (Connection c = sessions.openForRequest(target)) {
            targetSchema = resolveSchema(new MetadataReader(c), request.targetSchema(), target, "targetSchema");
        } catch (SQLException e) {
            throw JdbcSessions.unreachable(target, e);
        }

        try (Connection c = sessions.openForRequest(source)) {
            MetadataReader reader = new MetadataReader(c);
            String sourceSchema = resolveSchema(reader, request.sourceSchema(), source, "sourceSchema");
            if (source.id().equals(target.id()) && sourceSchema.equalsIgnoreCase(targetSchema)) {
                throw ApiException.invalid(Map.of("targetSchema", "The target is the same schema as the source"));
            }

            List<TableSpec> specs = request.tables() == null ? List.of() : request.tables();
            Map<String, TableRef> available = new HashMap<>();
            for (TableRef t : reader.tables(sourceSchema))
                available.putIfAbsent(t.name().toUpperCase(Locale.ROOT), t);
            if (specs.isEmpty()) {
                specs = reader.tables(sourceSchema).stream()
                        .filter(t -> "TABLE".equals(t.type()))
                        .map(t -> new TableSpec(t.name(), null, null, null, null, null, null))
                        .toList();
                if (specs.isEmpty()) {
                    throw ApiException.invalid(Map.of("tables", "Schema " + sourceSchema + " has no tables"));
                }
            }

            // resolve names first, then read full metadata for all chosen tables in one go
            List<String> resolved = new ArrayList<>();
            Set<String> seenSource = new HashSet<>();
            for (int i = 0; i < specs.size(); i++) {
                TableSpec spec = specs.get(i);
                TableRef ref = available.get(spec.sourceTable().trim().toUpperCase(Locale.ROOT));
                if (ref == null) {
                    errors.putIfAbsent(
                            "tables[" + i + "].sourceTable", spec.sourceTable() + " was not found in " + sourceSchema);
                    resolved.add(null);
                    continue;
                }
                if (!seenSource.add(ref.name().toUpperCase(Locale.ROOT))) {
                    errors.putIfAbsent("tables[" + i + "].sourceTable", ref.name() + " is listed twice");
                }
                resolved.add(ref.name());
            }
            if (!errors.isEmpty()) throw ApiException.invalid(errors);
            Map<String, TableMeta> metas = new HashMap<>();
            for (TableMeta m : reader.tables(sourceSchema, resolved)) metas.put(m.name(), m);

            Migration migration = new Migration(
                    request.name().trim(),
                    blankToNull(request.description()),
                    source.id(),
                    source.name(),
                    Credentials.type(source),
                    sourceSchema,
                    target.id(),
                    target.name(),
                    Credentials.type(target),
                    targetSchema,
                    options,
                    user,
                    now);
            Set<String> seenTarget = new HashSet<>();
            for (int i = 0; i < specs.size(); i++) {
                TableSpec spec = specs.get(i);
                TableMeta meta = metas.get(resolved.get(i));
                String field = "tables[" + i + "]";
                String targetName =
                        spec.targetTable() == null || spec.targetTable().isBlank()
                                ? names.table(meta.name())
                                : spec.targetTable().trim();
                if (targetName.length() > targetDialect.maxIdentifierLength()) {
                    errors.putIfAbsent(
                            field + ".targetTable",
                            "Use at most " + targetDialect.maxIdentifierLength() + " characters on "
                                    + targetDialect.type().label());
                }
                if (!seenTarget.add(targetName.toUpperCase(Locale.ROOT))) {
                    errors.putIfAbsent(field + ".targetTable", "Two tables would be written to " + targetName);
                }
                RowTransformer transformer;
                try {
                    transformer = new RowTransformer(
                            meta.columns(),
                            sourceDialect::toCanonical,
                            names::column,
                            spec.columns(),
                            spec.computedColumns());
                } catch (IllegalArgumentException e) {
                    errors.putIfAbsent(field + ".columns", meta.name() + ": " + e.getMessage());
                    continue;
                }
                String whereProblem = SqlGuard.whereProblem(spec.whereClause());
                if (whereProblem != null) {
                    errors.putIfAbsent(field + ".whereClause", whereProblem);
                } else if (spec.whereClause() != null && !spec.whereClause().isBlank()) {
                    String problem = tryFilter(c, sourceDialect, sourceSchema, meta, transformer, spec.whereClause());
                    if (problem != null) errors.putIfAbsent(field + ".whereClause", problem);
                }
                String incremental = incrementalColumn(spec, meta, sourceDialect, options, field, errors);
                boolean large = transformer.readColumns().stream()
                        .map(sourceDialect::toCanonical)
                        .map(CanonicalType::kind)
                        .anyMatch(k -> k.isLarge());
                migration.addTable(new TableTask(
                        meta.name(),
                        targetName,
                        blankToNull(spec.whereClause()),
                        spec.rowLimit(),
                        spec.columns() == null || spec.columns().isEmpty() ? null : json.write(spec.columns()),
                        spec.computedColumns() == null || spec.computedColumns().isEmpty()
                                ? null
                                : json.write(spec.computedColumns()),
                        large,
                        incremental));
            }
            if (!errors.isEmpty()) throw ApiException.invalid(errors);
            return migration;
        } catch (SQLException e) {
            throw JdbcSessions.unreachable(source, e);
        }
    }

    /**
     * The source column of an incremental copy, as the database spells it; null for a full copy (errors are added to
     * {@code errors}).
     */
    private static String incrementalColumn(
            TableSpec spec,
            TableMeta meta,
            Dialect dialect,
            MigrationOptions options,
            String field,
            Map<String, String> errors) {
        if (spec.incrementalColumn() == null || spec.incrementalColumn().isBlank()) return null;
        String key = field + ".incrementalColumn";
        ColumnMeta column = meta.column(spec.incrementalColumn().trim()).orElse(null);
        if (column == null) {
            errors.putIfAbsent(
                    key,
                    meta.name() + " has no column " + spec.incrementalColumn().trim());
            return null;
        }
        CanonicalType type = dialect.toCanonical(column);
        if (!Watermarks.supports(type.kind())) {
            errors.putIfAbsent(
                    key,
                    column.name() + " is " + type.kind().name().toLowerCase(Locale.ROOT)
                            + ": choose a number, date or timestamp column whose values grow");
        } else if (options.getLoadMode() == LoadMode.TRUNCATE_INSERT) {
            errors.putIfAbsent(
                    key,
                    "An incremental copy adds to the target: choose the load mode \"append\" or"
                            + " \"insert or update\" instead of emptying the target first");
        } else if (spec.rowLimit() != null) {
            errors.putIfAbsent(key, "An incremental copy cannot have a row limit: remove one of the two");
        }
        return column.name();
    }

    /** Runs the filter on one row, so a typo is reported now and not in the middle of a run. */
    private static String tryFilter(
            Connection c, Dialect dialect, String schema, TableMeta meta, RowTransformer transformer, String where) {
        String sql = SqlBuilder.select(
                dialect,
                schema,
                meta.name(),
                transformer.readColumns(),
                transformer.readColumns().stream().map(dialect::toCanonical).toList(),
                SqlGuard.wrap(where),
                List.of(),
                1);
        try (Statement st = c.createStatement()) {
            st.setQueryTimeout(30);
            st.setMaxRows(1);
            st.executeQuery(sql).close();
            return null;
        } catch (SQLException e) {
            return "The source does not accept this filter: " + ConnectionTester.describe(e);
        }
    }

    static String resolveSchema(MetadataReader reader, String schema, ConnectionCredentials c, String field)
            throws SQLException {
        String wanted = schema.trim();
        List<String> all = reader.schemas(true);
        for (String s : all) if (s.equals(wanted)) return s;
        for (String s : all) if (s.equalsIgnoreCase(wanted)) return s;
        throw ApiException.invalid(Map.of(field, "Schema " + wanted + " was not found in " + c.name()));
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
