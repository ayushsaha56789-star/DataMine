package com.datamine.dialect.data;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Lenient conversions between the Java types values travel as (read side, transforms, bind side). */
public final class Values {

    private static final Set<String> TRUE_WORDS = Set.of("TRUE", "T", "Y", "YES", "1", "ON");
    private static final Set<String> FALSE_WORDS = Set.of("FALSE", "F", "N", "NO", "0", "OFF");
    private static final DateTimeFormatter TIMESTAMP_TEXT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss[.SSSSSSSSS]");

    private Values() {}

    public static String asString(Object v) {
        if (v == null) return null;
        if (v instanceof String s) return s;
        if (v instanceof BigDecimal d) return d.toPlainString();
        if (v instanceof Double || v instanceof Float)
            return BigDecimal.valueOf(((Number) v).doubleValue())
                    .stripTrailingZeros()
                    .toPlainString();
        if (v instanceof Timestamp ts) return formatDateTime(ts.toLocalDateTime());
        if (v instanceof LocalDateTime ldt) return formatDateTime(ldt);
        if (v instanceof Date d) return d.toLocalDate().toString();
        if (v instanceof Time t) return t.toLocalTime().toString();
        if (v instanceof OffsetDateTime odt) return odt.toString();
        if (v instanceof byte[] b) return "0x" + HexFormat.of().withUpperCase().formatHex(b);
        return v.toString();
    }

    private static String formatDateTime(LocalDateTime ldt) {
        String s = ldt.toLocalDate() + " " + ldt.toLocalTime().withNano(0);
        if (ldt.toLocalTime().getSecond() == 0 && ldt.toLocalTime().toString().length() == 5) s += ":00";
        if (ldt.getNano() > 0) {
            String nanos = String.format("%09d", ldt.getNano()).replaceAll("0+$", "");
            s += "." + nanos;
        }
        return s;
    }

    public static BigDecimal toBigDecimal(Object v) {
        if (v == null) return null;
        if (v instanceof BigDecimal d) return d;
        if (v instanceof Long || v instanceof Integer || v instanceof Short || v instanceof Byte)
            return BigDecimal.valueOf(((Number) v).longValue());
        if (v instanceof Number n) return new BigDecimal(n.toString());
        if (v instanceof Boolean b) return b ? BigDecimal.ONE : BigDecimal.ZERO;
        String s = asString(v).trim().replace("_", "").replace(" ", "");
        if (s.isEmpty()) return null;
        try {
            return new BigDecimal(s);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("'" + abbreviate(asString(v)) + "' is not a number");
        }
    }

    public static Long toLong(Object v) {
        BigDecimal d = toBigDecimal(v);
        if (d == null) return null;
        try {
            return d.longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("'" + d.toPlainString() + "' is not a whole number in range");
        }
    }

    public static Boolean toBoolean(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        if (v instanceof Number n) return n.doubleValue() != 0;
        String s = asString(v).trim().toUpperCase(Locale.ROOT);
        if (s.isEmpty()) return null;
        if (TRUE_WORDS.contains(s)) return true;
        if (FALSE_WORDS.contains(s)) return false;
        throw new IllegalArgumentException("'" + abbreviate(asString(v)) + "' is not a boolean");
    }

    public static Timestamp toTimestamp(Object v) {
        if (v == null) return null;
        if (v instanceof Timestamp ts) return ts;
        if (v instanceof LocalDateTime ldt) return Timestamp.valueOf(ldt);
        if (v instanceof OffsetDateTime odt)
            return Timestamp.valueOf(odt.atZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
        if (v instanceof ZonedDateTime zdt)
            return Timestamp.valueOf(zdt.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
        if (v instanceof Instant i) return Timestamp.from(i);
        if (v instanceof Date d) return Timestamp.valueOf(d.toLocalDate().atStartOfDay());
        if (v instanceof Time t) return Timestamp.valueOf(LocalDate.EPOCH.atTime(t.toLocalTime()));
        if (v instanceof java.util.Date d) return new Timestamp(d.getTime());
        if (v instanceof LocalDate ld) return Timestamp.valueOf(ld.atStartOfDay());
        String s = asString(v).trim();
        if (s.isEmpty()) return null;
        try {
            return Timestamp.valueOf(LocalDateTime.parse(s.replace(' ', 'T')));
        } catch (DateTimeParseException e) {
            try {
                return Timestamp.valueOf(LocalDate.parse(s).atStartOfDay());
            } catch (DateTimeParseException e2) {
                try {
                    return Timestamp.valueOf(LocalDateTime.parse(s, TIMESTAMP_TEXT));
                } catch (DateTimeParseException e3) {
                    throw new IllegalArgumentException(
                            "'" + abbreviate(s) + "' is not a timestamp (expected yyyy-MM-dd HH:mm:ss)");
                }
            }
        }
    }

    public static Date toDate(Object v) {
        if (v == null) return null;
        if (v instanceof Date d) return d;
        if (v instanceof LocalDate ld) return Date.valueOf(ld);
        if (v instanceof String s) {
            String t = s.trim();
            if (t.isEmpty()) return null;
            if (t.length() == 10) {
                try {
                    return Date.valueOf(LocalDate.parse(t));
                } catch (DateTimeParseException e) {
                    throw new IllegalArgumentException("'" + abbreviate(t) + "' is not a date (expected yyyy-MM-dd)");
                }
            }
        }
        return Date.valueOf(toTimestamp(v).toLocalDateTime().toLocalDate());
    }

    public static Time toTime(Object v) {
        if (v == null) return null;
        if (v instanceof Time t) return t;
        if (v instanceof LocalTime lt) return Time.valueOf(lt);
        if (v instanceof String s) {
            String t = s.trim();
            if (t.isEmpty()) return null;
            try {
                return Time.valueOf(LocalTime.parse(t));
            } catch (DateTimeParseException e) {
                return Time.valueOf(toTimestamp(t).toLocalDateTime().toLocalTime());
            }
        }
        return Time.valueOf(toTimestamp(v).toLocalDateTime().toLocalTime());
    }

    public static OffsetDateTime toOffsetDateTime(Object v) {
        if (v == null) return null;
        if (v instanceof OffsetDateTime odt) return odt;
        if (v instanceof ZonedDateTime zdt) return zdt.toOffsetDateTime();
        if (v instanceof String s) {
            String t = s.trim();
            if (t.isEmpty()) return null;
            try {
                return OffsetDateTime.parse(t.replace(' ', 'T'));
            } catch (DateTimeParseException ignored) {
                // no offset in the text: treat it as UTC
            }
        }
        return toTimestamp(v).toLocalDateTime().atOffset(ZoneOffset.UTC);
    }

    public static byte[] toBytes(Object v) {
        if (v == null) return null;
        if (v instanceof byte[] b) return b;
        if (v instanceof UUID u) {
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(16);
            bb.putLong(u.getMostSignificantBits()).putLong(u.getLeastSignificantBits());
            return bb.array();
        }
        String s = asString(v);
        if (s.startsWith("0x") || s.startsWith("0X")) {
            try {
                return HexFormat.of().parseHex(s.substring(2));
            } catch (IllegalArgumentException ignored) {
                // not hex after all
            }
        }
        return s.getBytes(StandardCharsets.UTF_8);
    }

    public static UUID toUuid(Object v) {
        if (v == null) return null;
        if (v instanceof UUID u) return u;
        if (v instanceof byte[] b && b.length == 16) {
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b);
            return new UUID(bb.getLong(), bb.getLong());
        }
        String s = asString(v).trim();
        if (s.isEmpty()) return null;
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'" + abbreviate(s) + "' is not a UUID");
        }
    }

    public static String abbreviate(String s) {
        if (s == null) return "null";
        return s.length() > 60 ? s.substring(0, 57) + "..." : s;
    }
}
