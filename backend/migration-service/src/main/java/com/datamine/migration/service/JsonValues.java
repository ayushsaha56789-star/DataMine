package com.datamine.migration.service;

import com.datamine.dialect.data.Values;

import java.math.BigDecimal;

/** Turns database values into JSON scalars a browser can show safely (previews). */
final class JsonValues {

    private static final long MAX_SAFE_INTEGER = 9_007_199_254_740_991L;
    private static final int MAX_TEXT = 1000;

    private JsonValues() {}

    static Object of(Object v) {
        return switch (v) {
            case null -> null;
            case Boolean b -> b;
            case Short s -> s;
            case Integer i -> i;
            case Long l -> Math.abs(l) <= MAX_SAFE_INTEGER ? l : l.toString();
            case BigDecimal d -> d.precision() <= 15 ? d : d.toPlainString();
            case Float f -> f.isNaN() || f.isInfinite() ? f.toString() : f;
            case Double d -> d.isNaN() || d.isInfinite() ? d.toString() : d;
            case byte[] bytes -> "<binary " + bytes.length + " bytes>";
            case String s -> clip(s);
            default -> clip(Values.asString(v));
        };
    }

    private static String clip(String s) {
        return s == null || s.length() <= MAX_TEXT ? s : s.substring(0, MAX_TEXT) + "…";
    }
}
