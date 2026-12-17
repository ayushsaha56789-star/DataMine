package com.datamine.dialect.data;

import com.datamine.dialect.types.CanonicalKind;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.Set;

/**
 * High-water marks of incremental copies: the highest value of a growing column (an id, a last-modified time)
 * that a copy has reached, kept as text between runs and turned back into a value of the column's type to bind.
 */
public final class Watermarks {

    /** Column kinds whose values can only grow in a meaningful order. */
    public static final Set<CanonicalKind> SUPPORTED = EnumSet.of(
            CanonicalKind.TINYINT,
            CanonicalKind.SMALLINT,
            CanonicalKind.INTEGER,
            CanonicalKind.BIGINT,
            CanonicalKind.DECIMAL,
            CanonicalKind.DATE,
            CanonicalKind.TIMESTAMP,
            CanonicalKind.TIMESTAMP_TZ);

    private Watermarks() {}

    public static boolean supports(CanonicalKind kind) {
        return SUPPORTED.contains(kind);
    }

    /**
     * A value read with {@link ValueReader} as text: numbers in plain notation, dates and times in ISO-8601
     * (2026-12-17, 2026-12-17T10:15:30.123456, 2026-12-17T10:15:30Z). Null stays null.
     */
    public static String encode(Object value) {
        if (value == null) return null;
        if (value instanceof BigDecimal d) return d.stripTrailingZeros().toPlainString();
        if (value instanceof Number n) return new BigDecimal(n.toString()).toPlainString();
        if (value instanceof Timestamp ts) return ts.toLocalDateTime().toString();
        if (value instanceof Date d) return d.toLocalDate().toString();
        if (value instanceof OffsetDateTime odt) return odt.toString();
        if (value instanceof LocalDateTime ldt) return ldt.toString();
        if (value instanceof LocalDate ld) return ld.toString();
        throw new IllegalArgumentException(
                "A " + value.getClass().getSimpleName() + " value cannot be a high-water mark");
    }

    /**
     * The mark after a completed copy of the window {@code from} .. {@code to}: {@code to}, unless the source has no
     * value yet or its highest value went down (rows deleted), in which case the old mark stays.
     */
    public static String advance(String from, String to, CanonicalKind kind) {
        if (to == null) return from;
        if (from == null) return to;
        return compare(to, from, kind) >= 0 ? to : from;
    }

    /** Compares two marks of the same column as values (2 &lt; 10, earlier &lt; later). */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static int compare(String a, String b, CanonicalKind kind) {
        Object x = decode(a, kind);
        Object y = decode(b, kind);
        if (x instanceof OffsetDateTime ox && y instanceof OffsetDateTime oy) {
            return ox.toInstant().compareTo(oy.toInstant());
        }
        return ((Comparable) x).compareTo(y);
    }

    /** The value to bind for a column of this kind (bound with {@link ValueBinder}). */
    public static Object decode(String text, CanonicalKind kind) {
        if (text == null) return null;
        try {
            return switch (kind) {
                case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL -> new BigDecimal(text);
                case DATE -> LocalDate.parse(text);
                case TIMESTAMP -> LocalDateTime.parse(text);
                case TIMESTAMP_TZ -> OffsetDateTime.parse(text);
                default -> throw new IllegalArgumentException(kind + " columns cannot drive incremental copies");
            };
        } catch (NumberFormatException | DateTimeParseException e) {
            throw new IllegalArgumentException(
                    "The saved high-water mark '" + text + "' does not fit a " + kind + " column; reset it", e);
        }
    }
}
