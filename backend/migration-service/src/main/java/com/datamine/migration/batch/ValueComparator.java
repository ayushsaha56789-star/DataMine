package com.datamine.migration.batch;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.Values;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;

import org.w3c.dom.Document;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Whether a target value is the value the migration writes there. The expected value (a source value after the
 * column's transforms) is converted as the writer converts it for the target column, then both are compared as
 * values of the target column's type, not as text:
 *
 * <ul>
 *   <li>numbers by value (1.50 = 1.5), rounded to the column's scale; REAL and DOUBLE within their precision;
 *   <li>fixed-length text and binary without their padding; '' and NULL alike when Oracle is involved;
 *   <li>JSON by content (key order and spacing do not count), XML by its elements (spacing between tags,
 *       attribute order and quoting do not count);
 *   <li>times within the precision the column keeps (SQL Server {@code datetime} keeps 1/300 s), times with an
 *       offset by the instant they name.
 * </ul>
 *
 * Not thread-safe (one per table compare).
 */
final class ValueComparator {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern XML_DECLARATION = Pattern.compile("^\\s*<\\?xml[^>]*\\?>");
    private static final Pattern BETWEEN_TAGS = Pattern.compile(">\\s+<");
    private static final long MICROSECOND = 1_000L;
    private static final long MILLISECOND = 1_000_000L;
    private static final int SHOWN_TEXT = 200;
    private static final int SHOWN_BYTES = 32;

    private static final ErrorHandler QUIET = new ErrorHandler() {
        @Override
        public void warning(SAXParseException e) {
            // ignored
        }

        @Override
        public void error(SAXParseException e) throws SAXParseException {
            throw e;
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXParseException {
            throw e;
        }
    };

    /** A key part for NULL (keys of map lookups cannot hold null). */
    private static final Object NULL_KEY = new Object() {
        @Override
        public String toString() {
            return "NULL";
        }
    };

    private final Dialect target;
    private final boolean oracle;
    private DocumentBuilder xml;

    ValueComparator(Dialect source, Dialect target) {
        this.target = target;
        this.oracle = source.emptyStringIsNull() || target.emptyStringIsNull();
    }

    /**
     * The value the writer stores for {@code value} in a column of {@code type}, in the form {@link #same} compares.
     *
     * @param notNull the target column is NOT NULL (Oracle stores a space for an empty string there)
     * @throws RuntimeException when the writer could not convert it either (the copy fails or skips that row)
     */
    Object expected(Object value, CanonicalType type, boolean notNull) {
        if (value == null) return null;
        if (textual(type.kind())) {
            String s = value instanceof BigDecimal d ? d.toPlainString() : Values.asString(value);
            if (target.rejectsNulCharacters() && s.indexOf('\u0000') >= 0) s = s.replace("\u0000", "");
            if (target.emptyStringIsNull() && s.isEmpty()) return notNull ? " " : null;
            return s;
        }
        return normal(value, type.kind());
    }

    /** A value read from the target, in the form {@link #same} compares. */
    Object actual(Object value, CanonicalType type) {
        if (value == null) return null;
        if (textual(type.kind())) return Values.asString(value);
        if (value instanceof String s) {
            // a native type read as text: compared as text when it does not read as the type
            try {
                return normal(s, type.kind());
            } catch (RuntimeException e) {
                return s;
            }
        }
        return normal(value, type.kind());
    }

    /** Both values as {@link #expected} and {@link #actual} return them. */
    boolean same(Object expected, Object actual, CanonicalType type) {
        if (expected == null || actual == null) {
            if (expected == actual) return true;
            Object other = expected == null ? actual : expected;
            return oracle && textual(type.kind()) && other instanceof String s && s.isEmpty();
        }
        return switch (type.kind()) {
            case TINYINT, SMALLINT, INTEGER, BIGINT, DECIMAL -> sameNumber(expected, actual, type);
            case REAL -> sameFloatingPoint(expected, actual, 1e-6);
            case DOUBLE -> sameFloatingPoint(expected, actual, 1e-12);
            case CHAR, NCHAR -> unpadded(Values.asString(expected)).equals(unpadded(Values.asString(actual)));
            case VARCHAR, NVARCHAR, CLOB, NCLOB -> Values.asString(expected).equals(Values.asString(actual));
            case JSON -> sameJson(Values.asString(expected), Values.asString(actual));
            case XML -> sameXml(Values.asString(expected), Values.asString(actual));
            case BINARY -> sameBytes(expected, actual, true);
            case VARBINARY, BLOB -> sameBytes(expected, actual, false);
            case TIME ->
                expected instanceof LocalTime x && actual instanceof LocalTime y
                        ? Duration.between(x, y).abs().toNanos() < tolerance(type, MILLISECOND)
                        : sameText(expected, actual);
            case TIMESTAMP ->
                expected instanceof LocalDateTime x && actual instanceof LocalDateTime y
                        ? Duration.between(x, y).abs().toNanos() < tolerance(type, MICROSECOND)
                        : sameText(expected, actual);
            case TIMESTAMP_TZ ->
                expected instanceof OffsetDateTime x && actual instanceof OffsetDateTime y
                        ? Duration.between(x.toInstant(), y.toInstant()).abs().toNanos() < tolerance(type, MICROSECOND)
                        : sameText(expected, actual);
            case BOOLEAN, DATE, UUID ->
                expected.getClass() == actual.getClass() ? expected.equals(actual) : sameText(expected, actual);
        };
    }

    /**
     * A key part in which equal values are equal (to find the target row of a source row): numbers without
     * trailing zeros, fixed-length text without its padding, bytes by content.
     *
     * @param value as {@link #expected} or {@link #actual} return it
     */
    Object key(Object value, CanonicalType type) {
        return switch (value) {
            case null -> NULL_KEY;
            case BigDecimal d -> d.signum() == 0 ? BigDecimal.ZERO : d.stripTrailingZeros();
            case String s -> type.kind() == CanonicalKind.CHAR || type.kind() == CanonicalKind.NCHAR ? unpadded(s) : s;
            case byte[] b -> ByteBuffer.wrap(type.kind() == CanonicalKind.BINARY ? Arrays.copyOf(b, unpadded(b)) : b);
            case OffsetDateTime odt -> odt.toInstant();
            default -> value;
        };
    }

    /** Keys that differ only in letter case or within a column's time precision (collations, rounding). */
    boolean sameKey(Object expected, Object actual, CanonicalType type) {
        if (same(expected, actual, type)) return true;
        return expected instanceof String x
                && actual instanceof String y
                && unpadded(x).equalsIgnoreCase(unpadded(y));
    }

    /** A value as shown with a difference: text clipped, bytes in hex. */
    static String display(Object value) {
        return switch (value) {
            case null -> null;
            case byte[] b ->
                "0x" + HexFormat.of().withUpperCase().formatHex(b, 0, Math.min(b.length, SHOWN_BYTES))
                        + (b.length > SHOWN_BYTES ? "… (" + b.length + " bytes)" : "");
            case Float f -> f.isNaN() || f.isInfinite() ? f.toString() : Values.asString(f);
            case Double d -> d.isNaN() || d.isInfinite() ? d.toString() : Values.asString(d);
            default -> {
                String s = Values.asString(value);
                yield s.length() <= SHOWN_TEXT ? s : s.substring(0, SHOWN_TEXT) + "… (" + s.length() + " characters)";
            }
        };
    }

    // ------------------------------------------------------------------ conversions

    private static boolean textual(CanonicalKind kind) {
        return kind.isText() || kind == CanonicalKind.JSON || kind == CanonicalKind.XML;
    }

    /** The value as the writer binds it for {@code kind}, as a Java value that compares by content. */
    private static Object normal(Object value, CanonicalKind kind) {
        return switch (kind) {
            case BOOLEAN -> Values.toBoolean(value);
            case TINYINT, SMALLINT, INTEGER, BIGINT -> {
                Long l = Values.toLong(value);
                yield l == null ? null : BigDecimal.valueOf(l);
            }
            case DECIMAL -> Values.toBigDecimal(value);
            case REAL -> {
                if (value instanceof Number n) yield n.floatValue();
                BigDecimal d = Values.toBigDecimal(value);
                yield d == null ? null : d.floatValue();
            }
            case DOUBLE -> {
                if (value instanceof Number n) yield n.doubleValue();
                BigDecimal d = Values.toBigDecimal(value);
                yield d == null ? null : d.doubleValue();
            }
            case CHAR, VARCHAR, NCHAR, NVARCHAR, CLOB, NCLOB, JSON, XML -> Values.asString(value);
            case UUID -> Values.toUuid(value);
            case BINARY, VARBINARY, BLOB -> Values.toBytes(value);
            case DATE -> {
                Date d = Values.toDate(value);
                yield d == null ? null : d.toLocalDate();
            }
            case TIME -> {
                Time t = Values.toTime(value);
                yield t == null ? null : t.toLocalTime();
            }
            case TIMESTAMP -> {
                Timestamp ts = Values.toTimestamp(value);
                yield ts == null ? null : ts.toLocalDateTime();
            }
            case TIMESTAMP_TZ -> Values.toOffsetDateTime(value);
        };
    }

    // ------------------------------------------------------------------ comparisons

    private static boolean sameText(Object expected, Object actual) {
        return Values.asString(expected).trim().equals(Values.asString(actual).trim());
    }

    private static boolean sameNumber(Object expected, Object actual, CanonicalType type) {
        if (!(expected instanceof BigDecimal x) || !(actual instanceof BigDecimal y)) return sameText(expected, actual);
        if (x.compareTo(y) == 0) return true;
        Integer scale = type.scale();
        if (type.kind() != CanonicalKind.DECIMAL || scale == null || x.scale() <= scale) return false;
        // the column keeps fewer decimals than the value has: the database rounded it
        return x.setScale(scale, RoundingMode.HALF_UP).compareTo(y) == 0
                || x.setScale(scale, RoundingMode.HALF_EVEN).compareTo(y) == 0;
    }

    private static boolean sameFloatingPoint(Object expected, Object actual, double relative) {
        if (!(expected instanceof Number x) || !(actual instanceof Number y)) return sameText(expected, actual);
        double a = x.doubleValue();
        double b = y.doubleValue();
        if (Double.compare(a, b) == 0) return true; // also NaN and the same infinity
        if (Double.isNaN(a) || Double.isNaN(b) || Double.isInfinite(a) || Double.isInfinite(b)) return false;
        double diff = Math.abs(a - b);
        return diff < Double.MIN_NORMAL || diff <= relative * Math.max(Math.abs(a), Math.abs(b));
    }

    private static boolean sameBytes(Object expected, Object actual, boolean padded) {
        if (!(expected instanceof byte[] x) || !(actual instanceof byte[] y)) return sameText(expected, actual);
        if (Arrays.equals(x, y)) return true;
        return padded && Arrays.equals(x, 0, unpadded(x), y, 0, unpadded(y));
    }

    /**
     * Below how many nanoseconds two times count as equal: one unit of the column's precision (the database rounds
     * or cuts the rest), 1/300 s rounding for SQL Server {@code datetime}, the minute for {@code smalldatetime}.
     *
     * @param unknown the unit when the column's precision is not known
     */
    private static long tolerance(CanonicalType type, long unknown) {
        String origin = type.originType() == null ? "" : type.originType().toUpperCase(Locale.ROOT);
        if (origin.equals("DATETIME")) return 4 * MILLISECOND;
        if (origin.equals("SMALLDATETIME")) return Duration.ofSeconds(30).toNanos() + 1;
        Integer digits = type.precision();
        if (digits == null) return unknown;
        if (digits >= 9) return 1;
        long unit = 1;
        for (int i = digits; i < 9; i++) unit *= 10;
        return unit;
    }

    private static final Comparator<JsonNode> JSON_VALUES = (a, b) -> {
        if (a.equals(b)) return 0;
        if (a.isNumber() && b.isNumber()) return a.decimalValue().compareTo(b.decimalValue()) == 0 ? 0 : 1;
        return 1;
    };

    private static boolean sameJson(String expected, String actual) {
        if (expected.equals(actual)) return true;
        try {
            return JSON.readTree(expected).equals(JSON_VALUES, JSON.readTree(actual));
        } catch (RuntimeException e) {
            return expected.strip().equals(actual.strip());
        }
    }

    private boolean sameXml(String expected, String actual) {
        if (expected.equals(actual)) return true;
        String x = squeezed(expected);
        String y = squeezed(actual);
        if (x.equals(y)) return true;
        Node a = parsedXml(x);
        Node b = parsedXml(y);
        return a != null && b != null && a.isEqualNode(b);
    }

    private static String squeezed(String xmlText) {
        String s = XML_DECLARATION.matcher(xmlText).replaceFirst("");
        return BETWEEN_TAGS.matcher(s.strip()).replaceAll("><");
    }

    /**
     * The XML (a document or a fragment) as a node, without spacing between elements; null when it is not XML. No
     * DOCTYPE is accepted and nothing outside the text is read.
     */
    private Node parsedXml(String content) {
        try {
            if (xml == null) xml = secureXmlBuilder();
            Document doc = xml.parse(new InputSource(new StringReader("<dm-compare>" + content + "</dm-compare>")));
            dropSpacing(doc.getDocumentElement());
            doc.normalizeDocument();
            return doc.getDocumentElement();
        } catch (Exception e) {
            return null;
        }
    }

    private static DocumentBuilder secureXmlBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        factory.setNamespaceAware(true);
        DocumentBuilder builder = factory.newDocumentBuilder();
        builder.setErrorHandler(QUIET); // not XML is an answer here, not something to print
        return builder;
    }

    private static void dropSpacing(Node node) {
        Node child = node.getFirstChild();
        while (child != null) {
            Node next = child.getNextSibling();
            if (child.getNodeType() == Node.TEXT_NODE && child.getNodeValue().isBlank()) node.removeChild(child);
            else if (child.getNodeType() == Node.ELEMENT_NODE) dropSpacing(child);
            child = next;
        }
    }

    private static String unpadded(String s) {
        int end = s.length();
        while (end > 0 && s.charAt(end - 1) == ' ') end--;
        return s.substring(0, end);
    }

    /** The length without trailing zero bytes (the padding of fixed-length binary columns). */
    private static int unpadded(byte[] b) {
        int end = b.length;
        while (end > 0 && b[end - 1] == 0) end--;
        return end;
    }
}
