package com.datamine.connection.service;

import com.datamine.dialect.data.ValueReader;
import com.datamine.dialect.data.Values;
import com.datamine.dialect.types.CanonicalType;

import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;

/**
 * Reads preview cells as JSON scalars a browser can show safely. Large objects are never read whole: text stops
 * after {@link #MAX_TEXT} characters and binary values are only measured.
 */
final class PreviewValues {

    static final int MAX_TEXT = 1000;
    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L; // 2^53 - 1, exact in JavaScript
    private static final int MAX_EXACT_DIGITS = 15;
    private static final long MAX_BINARY_SCAN = 64L * 1024 * 1024;

    private PreviewValues() {}

    static Object read(ResultSet rs, int index, CanonicalType type) throws SQLException {
        if (!type.readAsText()) {
            switch (type.kind()) {
                case BINARY, VARBINARY, BLOB -> {
                    return binary(rs.getBinaryStream(index));
                }
                case CLOB, NCLOB, JSON, XML -> {
                    return text(rs.getCharacterStream(index));
                }
                default -> {
                    // read below
                }
            }
        }
        return toJson(ValueReader.read(rs, index, type));
    }

    static Object toJson(Object v) {
        return switch (v) {
            case null -> null;
            case Boolean b -> b;
            case Short s -> s;
            case Integer i -> i;
            case Long l -> Math.abs(l) <= MAX_SAFE_INTEGER ? l : l.toString();
            case BigDecimal d -> d.precision() <= MAX_EXACT_DIGITS ? d : d.toPlainString();
            case Float f -> f.isNaN() || f.isInfinite() ? f.toString() : f;
            case Double d -> d.isNaN() || d.isInfinite() ? d.toString() : d;
            case String s -> clip(s);
            case byte[] bytes -> "<binary " + bytes.length + " bytes>";
            default -> clip(Values.asString(v));
        };
    }

    private static String text(Reader reader) throws SQLException {
        if (reader == null) return null;
        try (reader) {
            char[] buffer = new char[MAX_TEXT + 1];
            int filled = 0;
            int n;
            while (filled < buffer.length && (n = reader.read(buffer, filled, buffer.length - filled)) > 0) {
                filled += n;
            }
            return clip(new String(buffer, 0, filled));
        } catch (IOException e) {
            throw new SQLException("Cannot read a text value: " + e.getMessage(), e);
        }
    }

    private static String binary(InputStream in) throws SQLException {
        if (in == null) return null;
        try (in) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int n;
            while (total < MAX_BINARY_SCAN && (n = in.read(buffer)) > 0) total += n;
            return total >= MAX_BINARY_SCAN ? "<binary over 64 MB>" : "<binary " + total + " bytes>";
        } catch (IOException e) {
            throw new SQLException("Cannot read a binary value: " + e.getMessage(), e);
        }
    }

    private static String clip(String s) {
        if (s == null || s.length() <= MAX_TEXT) return s;
        return s.substring(0, MAX_TEXT) + "…";
    }
}
