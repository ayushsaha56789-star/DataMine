package com.datamine.connection.dto;

import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.ForeignKeyMeta;
import com.datamine.dialect.model.IndexMeta;
import com.datamine.dialect.model.PrimaryKeyMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.model.TableRef;

import java.util.List;

/** Response bodies of the metadata explorer ({@code /api/connections/{id}/...}). */
public final class ExplorerDtos {

    private ExplorerDtos() {}

    /** {@code type} is {@code TABLE} or {@code VIEW}. */
    public record TableSummary(String schema, String name, String type, String remarks) {
        public static TableSummary from(TableRef ref) {
            return new TableSummary(ref.schema(), ref.name(), ref.type(), ref.remarks());
        }
    }

    public record ColumnInfo(
            String name,
            int position,
            String typeName,
            Integer size,
            Integer scale,
            boolean nullable,
            String defaultValue,
            boolean autoIncrement,
            String remarks,
            String displayType) {

        public static ColumnInfo from(ColumnMeta c) {
            return new ColumnInfo(
                    c.name(),
                    c.position(),
                    c.typeName(),
                    c.size(),
                    c.scale(),
                    c.nullable(),
                    c.defaultValue(),
                    c.autoIncrement(),
                    c.remarks(),
                    c.displayType());
        }
    }

    public record KeyInfo(String name, List<String> columns) {
        public static KeyInfo from(PrimaryKeyMeta pk) {
            return pk == null ? null : new KeyInfo(pk.name(), pk.columns());
        }
    }

    /** Expression (function-based) index parts are shown as {@code (expression)}. */
    public record IndexInfo(String name, boolean unique, List<String> columns) {
        public static IndexInfo from(IndexMeta index) {
            return new IndexInfo(
                    index.name(),
                    index.unique(),
                    index.columns().stream()
                            .map(c -> c == null ? "(expression)" : c)
                            .toList());
        }
    }

    /** {@code onDelete} is NO_ACTION, CASCADE, SET_NULL, RESTRICT or SET_DEFAULT. */
    public record ForeignKeyInfo(
            String name,
            List<String> columns,
            String refSchema,
            String refTable,
            List<String> refColumns,
            String onDelete) {

        public static ForeignKeyInfo from(ForeignKeyMeta fk) {
            return new ForeignKeyInfo(
                    fk.name(), fk.columns(), fk.refSchema(), fk.refTable(), fk.refColumns(), fk.onDelete());
        }
    }

    public record TableDetail(
            String schema,
            String name,
            String type,
            String remarks,
            List<ColumnInfo> columns,
            KeyInfo primaryKey,
            List<IndexInfo> indexes,
            List<ForeignKeyInfo> foreignKeys) {

        public static TableDetail from(TableMeta t) {
            return new TableDetail(
                    t.schema(),
                    t.name(),
                    t.type(),
                    t.remarks(),
                    t.columns().stream().map(ColumnInfo::from).toList(),
                    KeyInfo.from(t.primaryKey()),
                    t.indexes().stream().map(IndexInfo::from).toList(),
                    t.foreignKeys().stream().map(ForeignKeyInfo::from).toList());
        }
    }

    /**
     * The first rows of a table as the database returns them. Values are JSON scalars: numbers that JavaScript
     * cannot hold exactly come as text, long text is cut at 1000 characters, binary values read
     * {@code <binary 16 bytes>}.
     */
    public record PreviewData(List<String> columns, List<List<Object>> rows, boolean truncated) {}

    public record RowCount(long rows) {}
}
