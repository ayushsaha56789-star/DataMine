package com.datamine.dialect.data;

import com.datamine.dialect.types.CanonicalType;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.Locale;

/** Reads a column value as a portable Java object chosen by the column's canonical type. */
public final class ValueReader {

    private ValueReader() {}

    public static Object read(ResultSet rs, int index, CanonicalType type) throws SQLException {
        if (type.readAsText()) return rs.getString(index);
        return switch (type.kind()) {
            case BOOLEAN -> {
                boolean b = rs.getBoolean(index);
                yield rs.wasNull() ? null : b;
            }
            case TINYINT, SMALLINT -> {
                short s = rs.getShort(index);
                yield rs.wasNull() ? null : s;
            }
            case INTEGER -> {
                int i = rs.getInt(index);
                yield rs.wasNull() ? null : i;
            }
            case BIGINT -> {
                long l = rs.getLong(index);
                yield rs.wasNull() ? null : l;
            }
            case DECIMAL -> {
                BigDecimal d = rs.getBigDecimal(index);
                yield d;
            }
            case REAL -> {
                float f = rs.getFloat(index);
                yield rs.wasNull() ? null : f;
            }
            case DOUBLE -> {
                double d = rs.getDouble(index);
                yield rs.wasNull() ? null : d;
            }
            case CHAR, VARCHAR, NCHAR, NVARCHAR, CLOB, NCLOB, JSON, XML -> rs.getString(index);
            case UUID -> {
                String s = rs.getString(index);
                yield s == null ? null : s.trim().toLowerCase(Locale.ROOT);
            }
            case BINARY, VARBINARY, BLOB -> rs.getBytes(index);
            case DATE -> rs.getDate(index);
            case TIME -> rs.getTime(index);
            case TIMESTAMP -> rs.getTimestamp(index);
            case TIMESTAMP_TZ -> {
                try {
                    yield rs.getObject(index, OffsetDateTime.class);
                } catch (SQLException | RuntimeException e) {
                    yield rs.getTimestamp(index);
                }
            }
        };
    }

    /** Reads a whole row of {@code types.length} columns starting at index 1. */
    public static Object[] readRow(ResultSet rs, CanonicalType[] types) throws SQLException {
        Object[] row = new Object[types.length];
        for (int i = 0; i < types.length; i++) row[i] = read(rs, i + 1, types[i]);
        return row;
    }
}
