package com.datamine.common.retention;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * How long records are kept: a number of days ({@code 365} or {@code 365d}), hours ({@code 12h}), minutes
 * ({@code 30m}) or seconds ({@code 45s}), or {@code forever} (also {@code 0}, {@code off} or {@code never}). A
 * number without a unit is days: never milliseconds, which would remove almost everything.
 *
 * @param duration how long, or null for ever
 */
public record Keep(Duration duration) {

    public static final Keep FOREVER = new Keep(null);

    private static final Pattern VALUE = Pattern.compile("(\\d{1,6})\\s*(d|days?|h|hours?|m|min|minutes?|s|seconds?)?");

    public static Keep parse(String setting, String value) {
        String v = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        if (v.equals("forever") || v.equals("off") || v.equals("never") || v.equals("0")) return FOREVER;
        Matcher m = VALUE.matcher(v);
        if (!m.matches()) {
            throw new IllegalArgumentException(setting + " is '" + value
                    + "': write a number of days (365 or 365d), hours (12h), minutes (30m), or forever");
        }
        long n = Long.parseLong(m.group(1));
        if (n == 0) return FOREVER;
        String unit = m.group(2) == null ? "d" : m.group(2);
        Duration d = switch (unit.charAt(0)) {
            case 'h' -> Duration.ofHours(n);
            case 'm' -> Duration.ofMinutes(n);
            case 's' -> Duration.ofSeconds(n);
            default -> Duration.ofDays(n);
        };
        return new Keep(d);
    }

    public boolean forever() {
        return duration == null;
    }

    /** For people: "365 days", "12 hours", "forever". */
    public String text() {
        if (duration == null) return "forever";
        long s = duration.toSeconds();
        if (s % 86_400 == 0) return plural(s / 86_400, "day");
        if (s % 3_600 == 0) return plural(s / 3_600, "hour");
        if (s % 60 == 0) return plural(s / 60, "minute");
        return plural(s, "second");
    }

    private static String plural(long n, String unit) {
        return n + " " + unit + (n == 1 ? "" : "s");
    }
}
