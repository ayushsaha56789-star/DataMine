package com.datamine.migration.service;

import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.client.ConnectionDirectory;
import com.datamine.common.web.ApiException;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.ValueReader;
import com.datamine.dialect.ddl.NameCase;
import com.datamine.dialect.ddl.NameMapper;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.transform.TransformException;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.dto.MigrationDtos.PreviewColumn;
import com.datamine.migration.dto.MigrationDtos.PreviewRequest;
import com.datamine.migration.dto.MigrationDtos.PreviewResponse;
import com.datamine.migration.dto.MigrationDtos.PreviewRow;
import com.datamine.migration.dto.MigrationDtos.TableSpec;

import org.springframework.stereotype.Service;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Before/after view of a table's column settings on a few real rows. Nothing is written anywhere. */
@Service
public class PreviewService {

    private static final int DEFAULT_ROWS = 20;

    private final ConnectionDirectory directory;
    private final JdbcSessions sessions;
    private final RuleClient rules;
    private final MigrationProperties properties;

    public PreviewService(
            ConnectionDirectory directory, JdbcSessions sessions, RuleClient rules, MigrationProperties properties) {
        this.directory = directory;
        this.sessions = sessions;
        this.rules = rules;
        this.properties = properties;
    }

    public PreviewResponse preview(PreviewRequest request) {
        TableSpec spec = request.table();
        String whereProblem = SqlGuard.whereProblem(spec.whereClause());
        if (whereProblem != null) throw ApiException.invalid(Map.of("table.whereClause", whereProblem));
        int limit = request.limit() == null
                ? DEFAULT_ROWS
                : Math.max(1, Math.min(request.limit(), properties.previewMaxRows()));
        ConnectionCredentials source =
                directory.get(request.sourceConnectionId().trim());
        Dialect sourceDialect = Dialects.of(Credentials.type(source));
        Dialect targetDialect = request.targetType() == null ? null : Dialects.of(request.targetType());
        TypeMapper types = targetDialect == null
                ? null
                : new TypeMapper(sourceDialect, targetDialect, rules.fetch().rules());
        NameMapper names =
                new NameMapper(targetDialect == null ? sourceDialect : targetDialect, NameCase.TARGET_DEFAULT);

        try (Connection c = sessions.openForRequest(source)) {
            MetadataReader reader = new MetadataReader(c);
            String schema = MigrationDefinitions.resolveSchema(reader, request.sourceSchema(), source, "sourceSchema");
            TableMeta meta = reader.table(schema, spec.sourceTable().trim())
                    .orElseThrow(() -> ApiException.invalid(
                            Map.of("table.sourceTable", spec.sourceTable() + " was not found in " + schema)));
            RowTransformer transformer;
            try {
                transformer = new RowTransformer(
                        meta.columns(),
                        sourceDialect::toCanonical,
                        names::column,
                        spec.columns(),
                        spec.computedColumns());
            } catch (IllegalArgumentException e) {
                throw ApiException.invalid(Map.of("table.columns", e.getMessage()));
            }
            List<ColumnMeta> readColumns = transformer.readColumns();
            List<CanonicalType> readTypes =
                    readColumns.stream().map(sourceDialect::toCanonical).toList();
            String sql = SqlBuilder.select(
                    sourceDialect,
                    schema,
                    meta.name(),
                    readColumns,
                    readTypes,
                    SqlGuard.wrap(spec.whereClause()),
                    meta.primaryKey() == null ? List.of() : meta.primaryKey().columns(),
                    limit);
            List<RowTransformer.OutputColumn> outputs = transformer.outputColumns();
            List<PreviewRow> rows = new ArrayList<>();
            try (Statement st = c.createStatement()) {
                st.setQueryTimeout(60);
                st.setMaxRows(limit);
                try (ResultSet rs = st.executeQuery(sql)) {
                    CanonicalType[] typeArray = readTypes.toArray(CanonicalType[]::new);
                    while (rs.next()) {
                        Object[] raw = ValueReader.readRow(rs, typeArray);
                        Map<String, Object> before = new LinkedHashMap<>();
                        for (int i = 0; i < readColumns.size(); i++)
                            before.put(readColumns.get(i).name(), JsonValues.of(raw[i]));
                        try {
                            Object[] out = transformer.apply(raw);
                            Map<String, Object> after = new LinkedHashMap<>();
                            for (int i = 0; i < outputs.size(); i++)
                                after.put(outputs.get(i).name(), JsonValues.of(out[i]));
                            rows.add(new PreviewRow(before, after, null));
                        } catch (TransformException e) {
                            rows.add(new PreviewRow(before, null, e.getMessage()));
                        }
                    }
                }
            } catch (SQLException e) {
                throw ApiException.invalid(
                        Map.of("table.whereClause", "The source refused the query: " + ConnectionTester.describe(e)));
            }
            List<PreviewColumn> columns = outputs.stream()
                    .map(o -> new PreviewColumn(
                            o.name(),
                            o.source() == null ? null : o.source().name(),
                            o.isComputed(),
                            o.transforms(),
                            types == null
                                    ? o.type().display()
                                    : (o.isComputed() || o.typeChanged() ? types.map(o.type()) : types.map(o.source()))
                                            .definition()))
                    .toList();
            String targetTable =
                    spec.targetTable() == null || spec.targetTable().isBlank()
                            ? names.table(meta.name())
                            : spec.targetTable().trim();
            return new PreviewResponse(meta.name(), targetTable, columns, rows);
        } catch (SQLException e) {
            throw JdbcSessions.unreachable(source, e);
        }
    }
}
