package com.datamine.migration.service;

import com.datamine.migration.domain.ScheduleKind;

import org.springframework.scheduling.support.CronExpression;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.TextStyle;
import java.time.zone.ZoneOffsetTransition;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Turns a schedule as the user writes it (a preset or a cron rule, and a time zone) into a cron expression, a
 * sentence that describes it, and the times it comes due. Presets and the user's five-field cron rules become
 * Spring's six-field expressions (seconds first); runs may come at most once a minute.
 */
public final class ScheduleRules {

    /** Hours that divide the day evenly, so "every N hours" means the same times every day. */
    public static final List<Integer> HOURS = List.of(1, 2, 3, 4, 6, 8, 12);

    public static final int LAST_DAY = -1;

    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private ScheduleRules() {}

    /** A rule that is known to be valid. */
    public record Rule(
            ScheduleKind kind,
            Integer everyHours,
            Integer minute,
            String time,
            Set<DayOfWeek> days,
            Integer dayOfMonth,
            String cronInput,
            String cron,
            ZoneId zone,
            String description) {

        /** The first time after {@code after}; null when the rule never comes due again. */
        public Instant next(Instant after) {
            ZonedDateTime next = nextAfter(CronExpression.parse(cron), after.atZone(zone));
            return next == null ? null : next.toInstant();
        }

        /** The next {@code count} times after {@code after}, in the rule's time zone. */
        public List<ZonedDateTime> upcoming(Instant after, int count) {
            CronExpression expression = CronExpression.parse(cron);
            List<ZonedDateTime> times = new ArrayList<>();
            ZonedDateTime t = after.atZone(zone);
            while (times.size() < count) {
                t = nextAfter(expression, t);
                if (t == null) break;
                times.add(t);
            }
            return times;
        }

        /**
         * The rule is matched against the wall clock of the zone, then placed in the zone: a time the clocks skip
         * (02:30 on the night they go forward) runs right after the jump (03:30), and a time that comes twice (the
         * night they go back) runs once, the first time.
         */
        private ZonedDateTime nextAfter(CronExpression expression, ZonedDateTime after) {
            LocalDateTime local = after.withZoneSameInstant(zone).toLocalDateTime();
            for (int i = 0; i < 8; i++) {
                ZonedDateTime match = expression.next(local.atZone(ZoneOffset.UTC));
                if (match == null) return null;
                local = match.toLocalDateTime();
                ZonedDateTime real = ZonedDateTime.ofLocal(local, zone, null);
                if (real.isAfter(after)) return real;
                // The second pass of a repeated hour: its times already came once, so go on from the end of it.
                ZoneOffsetTransition repeated = zone.getRules().getTransition(local);
                if (repeated != null && repeated.isOverlap()) {
                    local = repeated.getDateTimeBefore().minusNanos(1);
                }
            }
            return null;
        }

        /** MON,WED,FRI (stored form of {@link #days}). */
        public String daysText() {
            return days.isEmpty()
                    ? null
                    : days.stream().map(ScheduleRules::code).collect(Collectors.joining(","));
        }
    }

    /**
     * Checks a rule and compiles it. Problems are put into {@code errors} (field → message, for a 400 answer) and
     * the result is then null.
     */
    public static Rule compile(
            ScheduleKind kind,
            Integer everyHours,
            Integer minute,
            String time,
            Collection<String> days,
            Integer dayOfMonth,
            String cronInput,
            String timeZone,
            Instant now,
            Map<String, String> errors) {
        String zoneText = timeZone == null || timeZone.isBlank() ? "UTC" : timeZone.trim();
        ZoneId zone = null;
        try {
            zone = ZoneId.of(zoneText);
        } catch (DateTimeException e) {
            errors.put("timeZone", "Unknown time zone " + zoneText + ": use a name such as Europe/Berlin or UTC");
        }
        if (kind == null) {
            errors.put("kind", "Choose how often the migration runs");
            return null;
        }
        Integer hours = null;
        Integer atMinute = null;
        String atTime = null;
        Set<DayOfWeek> weekDays = EnumSet.noneOf(DayOfWeek.class);
        Integer monthDay = null;
        String input = null;
        String cron;
        String description;
        switch (kind) {
            case HOURLY -> {
                hours = everyHours == null ? 1 : everyHours;
                atMinute = minute == null ? 0 : minute;
                if (!HOURS.contains(hours)) {
                    errors.put(
                            "everyHours",
                            "Choose 1, 2, 3, 4, 6, 8 or 12 hours, so the runs are spread evenly over the day");
                }
                if (atMinute < 0 || atMinute > 59) errors.put("minute", "Choose a minute from 0 to 59");
                cron = "0 " + atMinute + " " + (hours == 1 ? "*" : "*/" + hours) + " * * *";
                String mm = String.format(Locale.ROOT, "%02d", atMinute);
                description =
                        hours == 1 ? "Every hour at :" + mm : "Every " + hours + " hours at :" + mm + ", from 00:" + mm;
            }
            case DAILY, WEEKDAYS, WEEKLY, MONTHLY -> {
                LocalTime at = time(time, errors);
                atTime = at == null ? null : at.format(HH_MM);
                String hm = at == null ? "0 0" : at.getMinute() + " " + at.getHour();
                switch (kind) {
                    case DAILY -> {
                        cron = "0 " + hm + " * * *";
                        description = "Every day at " + atTime;
                    }
                    case WEEKDAYS -> {
                        cron = "0 " + hm + " * * MON-FRI";
                        description = "Monday to Friday at " + atTime;
                    }
                    case WEEKLY -> {
                        weekDays = days(days, errors);
                        String codes = weekDays.isEmpty()
                                ? "MON"
                                : weekDays.stream().map(ScheduleRules::code).collect(Collectors.joining(","));
                        cron = "0 " + hm + " * * " + codes;
                        description = weekDays.size() == 7
                                ? "Every day at " + atTime
                                : "Every " + names(weekDays) + " at " + atTime;
                    }
                    default -> {
                        monthDay = dayOfMonth == null ? 1 : dayOfMonth;
                        if (monthDay != LAST_DAY && (monthDay < 1 || monthDay > 28)) {
                            errors.put(
                                    "dayOfMonth",
                                    "Choose a day from 1 to 28 (every month has it), or the last day of the month");
                        }
                        cron = "0 " + hm + " " + (monthDay == LAST_DAY ? "L" : monthDay) + " * *";
                        description = (monthDay == LAST_DAY
                                        ? "On the last day of every month"
                                        : "On day " + monthDay + " of every month")
                                + " at " + atTime;
                    }
                }
            }
            default -> {
                input = cronInput == null ? "" : cronInput.trim().replaceAll("\\s+", " ");
                cron = cronExpression(input, errors);
                description = "Custom rule " + input;
            }
        }
        if (!errors.isEmpty()) return null;
        try {
            CronExpression.parse(cron);
        } catch (IllegalArgumentException e) {
            errors.put(kind == ScheduleKind.CRON ? "cron" : "kind", "This is not a valid rule: " + e.getMessage());
            return null;
        }
        Rule rule = new Rule(
                kind,
                hours,
                atMinute,
                atTime,
                weekDays,
                monthDay,
                input,
                cron,
                zone,
                description + ", " + zone.getId() + " time");
        List<ZonedDateTime> next = rule.upcoming(now, 6);
        String field = kind == ScheduleKind.CRON ? "cron" : "kind";
        if (next.isEmpty()) {
            errors.put(field, "This rule never comes due");
            return null;
        }
        for (int i = 1; i < next.size(); i++) {
            if (Duration.between(next.get(i - 1), next.get(i)).compareTo(Duration.ofMinutes(1)) < 0) {
                errors.put(field, "A migration can run at most once a minute");
                return null;
            }
        }
        return rule;
    }

    /** ISO date-times with the zone's offset, e.g. 2026-12-18T02:00:00+05:30. */
    public static List<String> iso(List<ZonedDateTime> times) {
        return times.stream()
                .map(t -> t.format(DateTimeFormatter.ISO_OFFSET_DATE_TIME))
                .toList();
    }

    /** Five fields (minute hour day month weekday) get a leading 0 for the seconds; six are taken as they are. */
    private static String cronExpression(String input, Map<String, String> errors) {
        if (input.isEmpty()) {
            errors.put("cron", "Write the cron rule, for example 30 2 * * 1-5 (02:30 from Monday to Friday)");
            return "";
        }
        if (input.length() > 100) {
            errors.put("cron", "The rule is too long");
            return "";
        }
        if (input.startsWith("@")) return input;
        int fields = input.split(" ").length;
        if (fields == 5) return "0 " + input;
        if (fields == 6) return input;
        errors.put(
                "cron",
                "Write five fields (minute hour day month weekday), for example 30 2 * * 1-5; this rule has " + fields);
        return "";
    }

    private static LocalTime time(String text, Map<String, String> errors) {
        if (text == null || text.isBlank()) {
            errors.put("time", "Choose the time of day, for example 02:30");
            return null;
        }
        try {
            return LocalTime.parse(text.trim().length() == 4 ? "0" + text.trim() : text.trim(), HH_MM);
        } catch (DateTimeParseException e) {
            errors.put("time", "Give the time as HH:mm, for example 02:30");
            return null;
        }
    }

    private static Set<DayOfWeek> days(Collection<String> codes, Map<String, String> errors) {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
        if (codes != null) {
            for (String code : codes) {
                DayOfWeek day = day(code);
                if (day == null) {
                    errors.put("days", "Unknown day " + code + ": use MON, TUE, WED, THU, FRI, SAT or SUN");
                    return days;
                }
                days.add(day);
            }
        }
        if (days.isEmpty()) errors.put("days", "Choose at least one day of the week");
        return days;
    }

    private static DayOfWeek day(String code) {
        if (code == null) return null;
        String c = code.trim().toUpperCase(Locale.ROOT);
        for (DayOfWeek day : DayOfWeek.values()) {
            if (day.name().equals(c) || code(day).equals(c)) return day;
        }
        return null;
    }

    /** MON, TUE, ... */
    public static String code(DayOfWeek day) {
        return day.name().substring(0, 3);
    }

    /** "Monday, Wednesday and Friday". */
    private static String names(Set<DayOfWeek> days) {
        List<String> names = days.stream()
                .map(d -> d.getDisplayName(TextStyle.FULL, Locale.ENGLISH))
                .toList();
        if (names.size() <= 1) return names.isEmpty() ? "" : names.getFirst();
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }

    /** The stored days (MON,WED) as a list for the API. */
    public static List<String> dayList(String stored) {
        return stored == null || stored.isBlank() ? List.of() : List.of(stored.split(","));
    }
}
