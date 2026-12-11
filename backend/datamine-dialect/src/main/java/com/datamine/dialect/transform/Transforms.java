package com.datamine.dialect.transform;

import com.datamine.dialect.data.Values;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.time.temporal.TemporalAccessor;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Collectors;

/** Compiles {@link TransformSpec}s into ready-to-run functions. Parameters are validated once, up front. */
public final class Transforms {

    /** A validated transform: the value function plus the type it produces. */
    public record Compiled(TransformType type, UnaryOperator<Object> function, UnaryOperator<CanonicalType> typeRule) {

        public Object apply(Object value) {
            return function.apply(value);
        }

        public CanonicalType outputType(CanonicalType input) {
            return typeRule.apply(input);
        }
    }

    private Transforms() {}

    public static Compiled compile(TransformSpec spec) {
        TransformType type = TransformType.parse(spec.type());
        try {
            return build(type, spec);
        } catch (IllegalArgumentException | DateTimeException e) {
            throw new IllegalArgumentException(type.label() + ": " + e.getMessage(), e);
        }
    }

    private static Compiled build(TransformType type, TransformSpec s) {
        return switch (type) {
            case TRIM -> {
                String side = upper(s.side(), "BOTH");
                yield text(
                        type,
                        v -> switch (side) {
                            case "LEFT" -> v.stripLeading();
                            case "RIGHT" -> v.stripTrailing();
                            default -> v.strip();
                        },
                        keep());
            }
            case UPPERCASE -> text(type, v -> v.toUpperCase(Locale.ROOT), keep());
            case LOWERCASE -> text(type, v -> v.toLowerCase(Locale.ROOT), keep());
            case CAPITALIZE -> text(type, Transforms::capitalize, keep());
            case REPLACE -> {
                String find = required(s.find(), "'Find' is required");
                String replacement = s.replace() == null ? "" : s.replace();
                if (Boolean.TRUE.equals(s.regex())) {
                    Pattern pattern;
                    try {
                        pattern = Pattern.compile(find);
                    } catch (PatternSyntaxException e) {
                        throw new IllegalArgumentException("invalid regular expression: " + e.getDescription());
                    }
                    yield text(type, v -> pattern.matcher(v).replaceAll(replacement), keep());
                }
                yield text(type, v -> v.replace(find, replacement), keep());
            }
            case SUBSTRING -> {
                int start = Math.max(1, s.start() == null ? 1 : s.start());
                Integer length = s.length();
                if (length != null && length < 0) throw new IllegalArgumentException("length must not be negative");
                yield text(
                        type,
                        v -> {
                            int from = Math.min(start - 1, v.length());
                            int to = length == null ? v.length() : Math.min(v.length(), from + length);
                            return v.substring(from, to);
                        },
                        length == null ? keep() : withLength(length));
            }
            case TRUNCATE -> {
                int max = positive(s.length(), "'Max length' must be a positive number");
                yield text(
                        type,
                        v -> v.length() > max ? v.substring(0, max) : v,
                        in -> in.kind().hasLength() && in.length() != null
                                ? CanonicalType.sized(in.kind(), Math.min(in.length(), max))
                                : in);
            }
            case PAD -> {
                int length = positive(s.length(), "'Length' must be a positive number");
                String pad = s.padChar() == null || s.padChar().isEmpty()
                        ? " "
                        : s.padChar().substring(0, 1);
                boolean left = !"RIGHT".equals(upper(s.side(), "LEFT"));
                yield stringify(
                        type,
                        v -> {
                            if (v.length() >= length) return v;
                            String fill = pad.repeat(length - v.length());
                            return left ? fill + v : v + fill;
                        },
                        atLeast(length));
            }
            case EMPTY_TO_NULL -> new Compiled(type, v -> v instanceof String str && str.isBlank() ? null : v, keep());
            case NULL_IF -> {
                String target = s.value() == null ? "" : s.value();
                yield new Compiled(type, v -> v != null && target.equals(Values.asString(v)) ? null : v, keep());
            }
            case DEFAULT_IF_NULL -> {
                String value = required(s.value(), "'Default value' is required");
                yield new Compiled(type, v -> v == null ? value : v, atLeast(value.length()));
            }
            case CONSTANT -> {
                String value = s.value();
                yield new Compiled(type, v -> value, atLeast(value == null ? 0 : value.length()));
            }
            case MAP_VALUES -> {
                Map<String, String> mapping = s.mapping();
                if (mapping == null || mapping.isEmpty())
                    throw new IllegalArgumentException("add at least one mapping");
                String fallback = s.defaultValue() == null || s.defaultValue().isEmpty() ? null : s.defaultValue();
                int longest = mapping.values().stream()
                        .mapToInt(x -> x == null ? 0 : x.length())
                        .max()
                        .orElse(1);
                if (fallback != null) longest = Math.max(longest, fallback.length());
                int width = longest;
                yield new Compiled(
                        type,
                        v -> {
                            if (v == null) return mapping.containsKey("") ? mapping.get("") : null;
                            String key = Values.asString(v);
                            if (mapping.containsKey(key)) return mapping.get(key);
                            for (Map.Entry<String, String> e : mapping.entrySet()) {
                                if (e.getKey().equalsIgnoreCase(key.trim())) return e.getValue();
                            }
                            return fallback != null ? fallback : v;
                        },
                        in -> in.kind().isText()
                                ? widen(in, width)
                                : CanonicalType.sized(CanonicalKind.VARCHAR, Math.max(width, 32)));
            }
            case MASK -> {
                int keepFirst = Math.max(0, s.keepFirst() == null ? 0 : s.keepFirst());
                int keepLast = Math.max(0, s.keepLast() == null ? 4 : s.keepLast());
                String mask = s.maskChar() == null || s.maskChar().isEmpty()
                        ? "*"
                        : s.maskChar().substring(0, 1);
                yield stringify(
                        type,
                        v -> {
                            if (v.length() <= keepFirst + keepLast) return mask.repeat(v.length());
                            return v.substring(0, keepFirst)
                                    + mask.repeat(v.length() - keepFirst - keepLast)
                                    + v.substring(v.length() - keepLast);
                        },
                        in -> in.kind().isText() ? in : CanonicalType.sized(CanonicalKind.VARCHAR, 64));
            }
            case HASH -> {
                String salt = s.salt() == null ? "" : s.salt();
                yield stringify(type, v -> sha256(salt + v), fixed(CanonicalType.sized(CanonicalKind.VARCHAR, 64)));
            }
            case ROUND -> {
                int scale = s.scale() == null ? 0 : s.scale();
                yield number(
                        type,
                        d -> d.setScale(scale, RoundingMode.HALF_UP),
                        in -> in.kind() == CanonicalKind.DECIMAL
                                ? CanonicalType.decimal(in.precision(), Math.max(scale, 0))
                                : in.kind().isNumeric() ? in : CanonicalType.decimal(null, null));
            }
            case MATH -> {
                String op = upper(s.operator(), "MULTIPLY");
                BigDecimal operand = Values.toBigDecimal(required(s.operand(), "'Number' is required"));
                if (op.equals("DIVIDE") && operand.signum() == 0)
                    throw new IllegalArgumentException("cannot divide by zero");
                yield number(
                        type,
                        d -> switch (op) {
                            case "ADD" -> d.add(operand);
                            case "SUBTRACT" -> d.subtract(operand);
                            case "DIVIDE" ->
                                d.divide(operand, MathContext.DECIMAL128).stripTrailingZeros();
                            case "MULTIPLY" -> d.multiply(operand);
                            default -> throw new IllegalArgumentException("unknown operator " + op);
                        },
                        fixed(CanonicalType.decimal(null, null)));
            }
            case TO_NUMBER -> number(type, d -> d, fixed(CanonicalType.decimal(null, null)));
            case FORMAT_DATE -> {
                DateTimeFormatter formatter = formatter(required(s.pattern(), "'Pattern' is required"));
                yield new Compiled(
                        type,
                        v -> v == null ? null : formatDate(v, formatter),
                        fixed(CanonicalType.sized(CanonicalKind.VARCHAR, 64)));
            }
            case PARSE_DATE -> {
                String pattern = required(s.pattern(), "'Pattern' is required");
                DateTimeFormatter formatter = formatter(strictYears(pattern)).withResolverStyle(ResolverStyle.STRICT);
                boolean dateOnly = "DATE".equals(upper(s.outputType(), "DATE"));
                yield new Compiled(
                        type,
                        v -> v == null ? null : parseDate(v, formatter, pattern, dateOnly),
                        fixed(
                                dateOnly
                                        ? CanonicalType.of(CanonicalKind.DATE)
                                        : CanonicalType.temporal(CanonicalKind.TIMESTAMP, 6)));
            }
            case SHIFT_TIMEZONE -> {
                ZoneId from = ZoneId.of(
                        required(s.fromZone(), "'From zone' is required").trim());
                ZoneId to =
                        ZoneId.of(required(s.toZone(), "'To zone' is required").trim());
                yield new Compiled(
                        type,
                        v -> {
                            if (v == null) return null;
                            if (v instanceof OffsetDateTime odt)
                                return odt.atZoneSameInstant(to).toOffsetDateTime();
                            LocalDateTime local = Values.toTimestamp(v).toLocalDateTime();
                            return Timestamp.valueOf(
                                    local.atZone(from).withZoneSameInstant(to).toLocalDateTime());
                        },
                        keep());
            }
            case TO_STRING ->
                new Compiled(
                        type,
                        Values::asString,
                        in -> in.kind().isText() ? in : CanonicalType.sized(CanonicalKind.VARCHAR, 255));
            case TO_BOOLEAN -> {
                String list = s.trueValues() == null || s.trueValues().isBlank() ? "Y,YES,TRUE,T,1,ON" : s.trueValues();
                Set<String> truthy = Arrays.stream(list.split(","))
                        .map(x -> x.trim().toUpperCase(Locale.ROOT))
                        .filter(x -> !x.isEmpty())
                        .collect(Collectors.toSet());
                yield new Compiled(
                        type,
                        v -> {
                            if (v == null) return null;
                            if (v instanceof Boolean b) return b;
                            return truthy.contains(Values.asString(v).trim().toUpperCase(Locale.ROOT));
                        },
                        fixed(CanonicalType.of(CanonicalKind.BOOLEAN)));
            }
        };
    }

    // ------------------------------------------------------------------ builders

    /** Applies to strings only; other values pass through untouched. */
    private static Compiled text(TransformType type, UnaryOperator<String> f, UnaryOperator<CanonicalType> rule) {
        return new Compiled(type, v -> v instanceof String str ? f.apply(str) : v, rule);
    }

    /** Converts any non-null value to text first. */
    private static Compiled stringify(TransformType type, UnaryOperator<String> f, UnaryOperator<CanonicalType> rule) {
        return new Compiled(type, v -> v == null ? null : f.apply(Values.asString(v)), rule);
    }

    private static Compiled number(TransformType type, UnaryOperator<BigDecimal> f, UnaryOperator<CanonicalType> rule) {
        return new Compiled(
                type,
                v -> {
                    BigDecimal d = Values.toBigDecimal(v);
                    return d == null ? null : f.apply(d);
                },
                rule);
    }

    private static UnaryOperator<CanonicalType> keep() {
        return in -> in;
    }

    private static UnaryOperator<CanonicalType> fixed(CanonicalType out) {
        return in -> out;
    }

    private static UnaryOperator<CanonicalType> withLength(int length) {
        return in -> in.kind().hasLength() ? CanonicalType.sized(in.kind(), length) : in;
    }

    /** Text stays text but grows to fit {@code length}; other types become VARCHAR. */
    private static UnaryOperator<CanonicalType> atLeast(int length) {
        return in -> in.kind().isText()
                ? widen(in, length)
                : in.kind().isNumeric() || in.kind().isTemporal() || in.kind() == CanonicalKind.BOOLEAN
                        ? in
                        : CanonicalType.sized(CanonicalKind.VARCHAR, Math.max(length, 32));
    }

    private static CanonicalType widen(CanonicalType in, int length) {
        if (!in.kind().hasLength() || in.length() == null || in.length() >= length) return in;
        return CanonicalType.sized(
                in.kind() == CanonicalKind.CHAR
                        ? CanonicalKind.VARCHAR
                        : in.kind() == CanonicalKind.NCHAR ? CanonicalKind.NVARCHAR : in.kind(),
                length);
    }

    // ------------------------------------------------------------------ helpers

    private static String capitalize(String v) {
        StringBuilder sb = new StringBuilder(v.length());
        boolean start = true;
        for (char c : v.toCharArray()) {
            if (Character.isLetterOrDigit(c)) {
                sb.append(start ? Character.toUpperCase(c) : Character.toLowerCase(c));
                start = false;
            } else {
                sb.append(c);
                start = Character.isWhitespace(c) || c == '-' || c == '_';
            }
        }
        return sb.toString();
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static DateTimeFormatter formatter(String pattern) {
        try {
            return DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("invalid pattern '" + pattern + "'");
        }
    }

    /** STRICT resolving needs proleptic years ('u'); swap 'y' outside quoted literals. */
    private static String strictYears(String pattern) {
        StringBuilder sb = new StringBuilder(pattern.length());
        boolean quoted = false;
        for (char c : pattern.toCharArray()) {
            if (c == '\'') quoted = !quoted;
            sb.append(!quoted && c == 'y' ? 'u' : c);
        }
        return sb.toString();
    }

    private static String formatDate(Object v, DateTimeFormatter formatter) {
        if (v instanceof OffsetDateTime odt) return formatter.format(odt);
        if (v instanceof Date d) return formatter.format(d.toLocalDate().atStartOfDay());
        return formatter.format(Values.toTimestamp(v).toLocalDateTime());
    }

    private static Object parseDate(Object v, DateTimeFormatter formatter, String pattern, boolean dateOnly) {
        String text = Values.asString(v).trim();
        if (text.isEmpty()) return null;
        try {
            TemporalAccessor parsed = formatter.parse(text);
            LocalDate date = LocalDate.from(parsed);
            if (dateOnly) return Date.valueOf(date);
            LocalDateTime dt =
                    parsed.isSupported(ChronoField.HOUR_OF_DAY) ? LocalDateTime.from(parsed) : date.atStartOfDay();
            return Timestamp.valueOf(dt);
        } catch (DateTimeException e) {
            throw new TransformException("'" + Values.abbreviate(text) + "' does not match " + pattern);
        }
    }

    private static String upper(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String required(String value, String message) {
        if (value == null || value.isEmpty()) throw new IllegalArgumentException(message);
        return value;
    }

    private static int positive(Integer value, String message) {
        if (value == null || value <= 0) throw new IllegalArgumentException(message);
        return value;
    }

    /** Replaces {@code {COLUMN}} placeholders with values from {@code row} (case-insensitive names). */
    public static String renderTemplate(String template, Map<String, Object> row) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            Object value = row.get(m.group(1).trim().toUpperCase(Locale.ROOT));
            m.appendReplacement(sb, Matcher.quoteReplacement(value == null ? "" : Values.asString(value)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    public static final Pattern PLACEHOLDER = Pattern.compile("\\{([^{}]+)}");
}
