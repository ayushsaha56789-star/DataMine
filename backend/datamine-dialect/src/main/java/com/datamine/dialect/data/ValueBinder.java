package com.datamine.dialect.data;

import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

/**
 * Binds a value to an INSERT parameter for a target engine, converting it to what the target column expects
 * (booleans to 1/0 on Oracle, text to UUID on PostgreSQL, offsets to UTC on Db2, and so on).
 */
public final class ValueBinder {

    private final Dialect target;

    public ValueBinder(Dialect target) {
        this.target = target;
    }

    /**
     * @param nullSqlType the target column's {@link Types} code (used for NULLs), or {@link Integer#MIN_VALUE} if unknown
     * @param notNull     the target column is NOT NULL (Oracle empty-string handling)
     */
    public void bind(
            PreparedStatement ps, int index, Object value, CanonicalType type, int nullSqlType, boolean notNull)
            throws SQLException {
        if (value == null) {
            ps.setNull(index, nullSqlType == Integer.MIN_VALUE ? nullType(type) : nullSqlType);
            return;
        }
        boolean pg = target.type() == DatabaseType.POSTGRESQL;
        switch (type.kind()) {
            case BOOLEAN -> {
                Boolean b = Values.toBoolean(value);
                if (b == null) ps.setNull(index, nullSqlType == Integer.MIN_VALUE ? nullType(type) : nullSqlType);
                else if (target.supportsBoolean()) ps.setBoolean(index, b);
                else ps.setInt(index, b ? 1 : 0);
            }
            case TINYINT, SMALLINT -> ps.setShort(index, Values.toLong(value).shortValue());
            case INTEGER -> ps.setInt(index, Math.toIntExact(Values.toLong(value)));
            case BIGINT -> ps.setLong(index, Values.toLong(value));
            case DECIMAL -> ps.setBigDecimal(index, Values.toBigDecimal(value));
            case REAL ->
                ps.setFloat(
                        index,
                        value instanceof Number n
                                ? n.floatValue()
                                : Values.toBigDecimal(value).floatValue());
            case DOUBLE ->
                ps.setDouble(
                        index,
                        value instanceof Number n
                                ? n.doubleValue()
                                : Values.toBigDecimal(value).doubleValue());
            case CHAR, VARCHAR, CLOB -> ps.setString(index, text(value, notNull));
            case NCHAR, NVARCHAR, NCLOB -> {
                if (target.type() == DatabaseType.ORACLE) ps.setNString(index, text(value, notNull));
                else ps.setString(index, text(value, notNull));
            }
            case JSON, XML -> {
                if (pg) ps.setObject(index, text(value, notNull), Types.OTHER);
                else ps.setString(index, text(value, notNull));
            }
            case UUID -> {
                if (pg) ps.setObject(index, Values.toUuid(value));
                else ps.setString(index, Values.toUuid(value).toString());
            }
            case BINARY, VARBINARY, BLOB -> ps.setBytes(index, Values.toBytes(value));
            case DATE -> ps.setDate(index, Values.toDate(value));
            case TIME -> {
                if (target.type() == DatabaseType.ORACLE)
                    ps.setTimestamp(index, Values.toTimestamp(Values.toTime(value)));
                else ps.setTime(index, Values.toTime(value));
            }
            case TIMESTAMP -> ps.setTimestamp(index, Values.toTimestamp(value));
            case TIMESTAMP_TZ -> {
                OffsetDateTime odt = Values.toOffsetDateTime(value);
                if (target.type() == DatabaseType.DB2) {
                    ps.setTimestamp(
                            index,
                            Timestamp.valueOf(
                                    odt.atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()));
                } else {
                    ps.setObject(index, odt);
                }
            }
        }
    }

    private String text(Object value, boolean notNull) {
        String s = value instanceof BigDecimal d ? d.toPlainString() : Values.asString(value);
        if (target.rejectsNulCharacters() && s.indexOf('\u0000') >= 0) s = s.replace("\u0000", "");
        if (target.emptyStringIsNull() && notNull && s.isEmpty()) s = " ";
        return s;
    }

    /** SQL type for NULLs when the target column type is unknown (PostgreSQL maps CLOB/BLOB to large-object oids). */
    private int nullType(CanonicalType type) {
        if (target.type() == DatabaseType.POSTGRESQL) {
            switch (type.kind()) {
                case JSON, XML, UUID -> {
                    return Types.OTHER;
                }
                case CLOB, NCLOB -> {
                    return Types.VARCHAR;
                }
                case BLOB -> {
                    return Types.BINARY;
                }
                default -> {}
            }
        }
        return defaultSqlType(type);
    }

    public static int defaultSqlType(CanonicalType type) {
        return defaultSqlType(type.kind());
    }

    public static int defaultSqlType(CanonicalKind kind) {
        return switch (kind) {
            case BOOLEAN -> Types.BOOLEAN;
            case TINYINT, SMALLINT -> Types.SMALLINT;
            case INTEGER -> Types.INTEGER;
            case BIGINT -> Types.BIGINT;
            case DECIMAL -> Types.DECIMAL;
            case REAL -> Types.REAL;
            case DOUBLE -> Types.DOUBLE;
            case CHAR, NCHAR -> Types.CHAR;
            case VARCHAR, NVARCHAR, UUID -> Types.VARCHAR;
            case CLOB, NCLOB, JSON, XML -> Types.CLOB;
            case BINARY, VARBINARY -> Types.VARBINARY;
            case BLOB -> Types.BLOB;
            case DATE -> Types.DATE;
            case TIME -> Types.TIME;
            case TIMESTAMP -> Types.TIMESTAMP;
            case TIMESTAMP_TZ -> Types.TIMESTAMP_WITH_TIMEZONE;
        };
    }
}
