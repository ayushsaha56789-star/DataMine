package com.datamine.dialect.types;

import com.datamine.dialect.DatabaseType;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An engine-neutral column type.
 *
 * @param length     characters/bytes for CHAR, VARCHAR, NCHAR, NVARCHAR, BINARY, VARBINARY (null = unknown)
 * @param precision  total digits for DECIMAL (null = unbounded), fractional-second digits for TIME/TIMESTAMP
 * @param scale      digits after the decimal point for DECIMAL
 * @param readAsText the source value must be read as text (exotic native types: intervals, arrays, XMLTYPE, ...)
 * @param note       why the mapping is not exact, shown to users as a warning
 * @param origin     engine the type came from (null for user-declared types)
 * @param originType native base type name on {@code origin}
 */
public record CanonicalType(
        CanonicalKind kind,
        Integer length,
        Integer precision,
        Integer scale,
        boolean readAsText,
        String note,
        DatabaseType origin,
        String originType) {

    private static final Pattern SYNTAX =
            Pattern.compile("^\\s*([A-Za-z_ ]+?)\\s*(?:\\(\\s*(\\d+)\\s*(?:,\\s*(-?\\d+)\\s*)?\\))?\\s*$");

    public static CanonicalType of(CanonicalKind kind) {
        return new CanonicalType(kind, null, null, null, false, null, null, null);
    }

    public static CanonicalType sized(CanonicalKind kind, Integer length) {
        return new CanonicalType(kind, positiveOrNull(length), null, null, false, null, null, null);
    }

    public static CanonicalType decimal(Integer precision, Integer scale) {
        return new CanonicalType(
                CanonicalKind.DECIMAL,
                null,
                positiveOrNull(precision),
                precision == null || precision <= 0 ? null : (scale == null ? 0 : scale),
                false,
                null,
                null,
                null);
    }

    public static CanonicalType temporal(CanonicalKind kind, Integer fractionalDigits) {
        return new CanonicalType(
                kind,
                null,
                fractionalDigits == null || fractionalDigits < 0 ? null : fractionalDigits,
                null,
                false,
                null,
                null,
                null);
    }

    public CanonicalType asText(String why) {
        return new CanonicalType(kind, length, precision, scale, true, merge(note, why), origin, originType);
    }

    public CanonicalType withNote(String why) {
        return new CanonicalType(kind, length, precision, scale, readAsText, merge(note, why), origin, originType);
    }

    public CanonicalType from(DatabaseType db, String nativeType) {
        return new CanonicalType(kind, length, precision, scale, readAsText, note, db, nativeType);
    }

    public boolean isUnboundedDecimal() {
        return kind == CanonicalKind.DECIMAL && precision == null;
    }

    /** Portable spelling, e.g. {@code VARCHAR(100)}, {@code DECIMAL(10,2)}, {@code TIMESTAMP(6)}. */
    public String display() {
        return switch (kind) {
            case DECIMAL ->
                precision == null
                        ? "DECIMAL"
                        : "DECIMAL(" + precision + (scale != null && scale != 0 ? "," + scale : "") + ")";
            case TIME, TIMESTAMP, TIMESTAMP_TZ -> precision == null ? kind.name() : kind.name() + "(" + precision + ")";
            default -> kind.hasLength() && length != null ? kind.name() + "(" + length + ")" : kind.name();
        };
    }

    /**
     * Parses the portable syntax used in migration settings, e.g. {@code VARCHAR(200)}, {@code DECIMAL(12,2)},
     * {@code TIMESTAMP}. Common synonyms (INT, NUMERIC, TEXT, DATETIME, ...) are accepted.
     */
    public static CanonicalType parse(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Data type is empty");
        Matcher m = SYNTAX.matcher(text);
        if (!m.matches()) throw new IllegalArgumentException("Unrecognised data type '" + text + "'");
        String name = m.group(1).trim().toUpperCase(Locale.ROOT).replaceAll("\\s+", "_");
        Integer a = m.group(2) == null ? null : Integer.valueOf(m.group(2));
        Integer b = m.group(3) == null ? null : Integer.valueOf(m.group(3));
        CanonicalKind kind = switch (name) {
            case "BOOLEAN", "BOOL", "BIT" -> CanonicalKind.BOOLEAN;
            case "TINYINT" -> CanonicalKind.TINYINT;
            case "SMALLINT" -> CanonicalKind.SMALLINT;
            case "INTEGER", "INT" -> CanonicalKind.INTEGER;
            case "BIGINT", "LONG" -> CanonicalKind.BIGINT;
            case "DECIMAL", "NUMERIC", "NUMBER" -> CanonicalKind.DECIMAL;
            case "REAL", "FLOAT4" -> CanonicalKind.REAL;
            case "DOUBLE", "DOUBLE_PRECISION", "FLOAT", "FLOAT8" -> CanonicalKind.DOUBLE;
            case "CHAR", "CHARACTER" -> CanonicalKind.CHAR;
            case "VARCHAR", "STRING", "VARCHAR2" -> CanonicalKind.VARCHAR;
            case "NCHAR" -> CanonicalKind.NCHAR;
            case "NVARCHAR", "NVARCHAR2" -> CanonicalKind.NVARCHAR;
            case "CLOB", "TEXT" -> CanonicalKind.CLOB;
            case "NCLOB", "NTEXT" -> CanonicalKind.NCLOB;
            case "BINARY" -> CanonicalKind.BINARY;
            case "VARBINARY", "RAW" -> CanonicalKind.VARBINARY;
            case "BLOB", "BYTEA" -> CanonicalKind.BLOB;
            case "DATE" -> CanonicalKind.DATE;
            case "TIME" -> CanonicalKind.TIME;
            case "TIMESTAMP", "DATETIME", "DATETIME2" -> CanonicalKind.TIMESTAMP;
            case "TIMESTAMP_TZ", "TIMESTAMPTZ", "TIMESTAMP_WITH_TIME_ZONE", "DATETIMEOFFSET" ->
                CanonicalKind.TIMESTAMP_TZ;
            case "UUID", "GUID", "UNIQUEIDENTIFIER" -> CanonicalKind.UUID;
            case "JSON", "JSONB" -> CanonicalKind.JSON;
            case "XML" -> CanonicalKind.XML;
            default -> throw new IllegalArgumentException("Unrecognised data type '" + text + "'");
        };
        if (kind == CanonicalKind.DECIMAL) return decimal(a, b);
        if (kind == CanonicalKind.TIME || kind == CanonicalKind.TIMESTAMP || kind == CanonicalKind.TIMESTAMP_TZ) {
            return temporal(kind, a);
        }
        if (kind.hasLength()) return sized(kind, a);
        return of(kind);
    }

    private static Integer positiveOrNull(Integer v) {
        return v == null || v <= 0 ? null : v;
    }

    private static String merge(String a, String b) {
        if (a == null || a.isBlank()) return b;
        if (b == null || b.isBlank() || a.contains(b)) return a;
        return a + "; " + b;
    }
}
