package com.datamine.migration.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.datamine.migration.domain.ScheduleKind;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Schedule rules: every preset, custom cron rules, time zones with summer time, and what is refused. */
class ScheduleRulesTest {

    /** A Thursday afternoon. */
    private static final Instant NOW = Instant.parse("2026-12-17T13:07:00Z");

    @Test
    void hourlyRulesRunEveryFewHoursFromMidnight() {
        ScheduleRules.Rule every4 = compile(ScheduleKind.HOURLY, 4, 15, null, null, null, null, "UTC", NOW);
        assertThat(every4.cron()).isEqualTo("0 15 */4 * * *");
        assertThat(every4.description()).isEqualTo("Every 4 hours at :15, from 00:15, UTC time");
        assertThat(times(every4, NOW, 4))
                .containsExactly(
                        "2026-12-17T16:15:00Z", "2026-12-17T20:15:00Z", "2026-12-18T00:15:00Z", "2026-12-18T04:15:00Z");

        ScheduleRules.Rule hourly = compile(ScheduleKind.HOURLY, null, null, null, null, null, null, null, NOW);
        assertThat(hourly.description()).isEqualTo("Every hour at :00, UTC time");
        assertThat(hourly.next(NOW)).isEqualTo(Instant.parse("2026-12-17T14:00:00Z"));
    }

    @Test
    void dailyRulesFollowTheTimeZone() {
        ScheduleRules.Rule rule =
                compile(ScheduleKind.DAILY, null, null, "2:30", null, null, null, "Asia/Kolkata", NOW);
        assertThat(rule.time()).isEqualTo("02:30");
        assertThat(rule.description()).isEqualTo("Every day at 02:30, Asia/Kolkata time");
        // 13:07 UTC is 18:37 in India: the next 02:30 there is 21:00 UTC.
        assertThat(rule.next(NOW)).isEqualTo(Instant.parse("2026-12-17T21:00:00Z"));
        assertThat(ScheduleRules.iso(rule.upcoming(NOW, 2)))
                .containsExactly("2026-12-18T02:30:00+05:30", "2026-12-19T02:30:00+05:30");
    }

    @Test
    void weekdayWeeklyAndMonthlyRules() {
        ScheduleRules.Rule weekdays = compile(ScheduleKind.WEEKDAYS, null, null, "09:00", null, null, null, "UTC", NOW);
        assertThat(weekdays.description()).isEqualTo("Monday to Friday at 09:00, UTC time");
        assertThat(times(weekdays, NOW, 3))
                .containsExactly("2026-12-18T09:00:00Z", "2026-12-21T09:00:00Z", "2026-12-22T09:00:00Z");

        ScheduleRules.Rule weekly =
                compile(ScheduleKind.WEEKLY, null, null, "07:45", List.of("thu", "MONDAY"), null, null, "UTC", NOW);
        assertThat(weekly.daysText()).isEqualTo("MON,THU");
        assertThat(weekly.description()).isEqualTo("Every Monday and Thursday at 07:45, UTC time");
        assertThat(times(weekly, NOW, 3))
                .containsExactly("2026-12-21T07:45:00Z", "2026-12-24T07:45:00Z", "2026-12-28T07:45:00Z");

        ScheduleRules.Rule allWeek = compile(
                ScheduleKind.WEEKLY,
                null,
                null,
                "07:45",
                List.of("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN"),
                null,
                null,
                "UTC",
                NOW);
        assertThat(allWeek.description()).isEqualTo("Every day at 07:45, UTC time");

        ScheduleRules.Rule fifteenth = compile(ScheduleKind.MONTHLY, null, null, "06:00", null, 15, null, "UTC", NOW);
        assertThat(fifteenth.description()).isEqualTo("On day 15 of every month at 06:00, UTC time");
        assertThat(fifteenth.next(NOW)).isEqualTo(Instant.parse("2027-01-15T06:00:00Z"));

        ScheduleRules.Rule last =
                compile(ScheduleKind.MONTHLY, null, null, "23:00", null, ScheduleRules.LAST_DAY, null, "UTC", NOW);
        assertThat(last.description()).isEqualTo("On the last day of every month at 23:00, UTC time");
        assertThat(times(last, NOW, 4))
                .containsExactly(
                        "2026-12-31T23:00:00Z", "2027-01-31T23:00:00Z", "2027-02-28T23:00:00Z", "2027-03-31T23:00:00Z");
    }

    @Test
    void customRulesTakeFiveOrSixFieldsAndMacros() {
        ScheduleRules.Rule five =
                compile(ScheduleKind.CRON, null, null, null, null, null, "  30 2  * * 1-5 ", "UTC", NOW);
        assertThat(five.cron()).isEqualTo("0 30 2 * * 1-5");
        assertThat(five.cronInput()).isEqualTo("30 2 * * 1-5");
        assertThat(five.description()).isEqualTo("Custom rule 30 2 * * 1-5, UTC time");
        assertThat(five.next(NOW)).isEqualTo(Instant.parse("2026-12-18T02:30:00Z"));

        assertThat(compile(ScheduleKind.CRON, null, null, null, null, null, "15 0 12 * * SUN", "UTC", NOW)
                        .next(NOW))
                .isEqualTo(Instant.parse("2026-12-20T12:00:15Z"));
        assertThat(compile(ScheduleKind.CRON, null, null, null, null, null, "@daily", "UTC", NOW)
                        .next(NOW))
                .isEqualTo(Instant.parse("2026-12-18T00:00:00Z"));
    }

    @Test
    void summerTimeChangesRunOncePerDay() {
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        ScheduleRules.Rule daily =
                compile(ScheduleKind.DAILY, null, null, "02:30", null, null, null, "Europe/Berlin", NOW);

        // 28 March 2027: the clocks jump from 02:00 to 03:00, so 02:30 runs right after the jump.
        assertThat(zoned(daily, Instant.parse("2027-03-27T12:00:00Z"), 2, berlin))
                .containsExactly("2027-03-28T03:30+02:00[Europe/Berlin]", "2027-03-29T02:30+02:00[Europe/Berlin]");

        // 31 October 2027: 02:00 to 03:00 comes twice; 02:30 runs the first time only.
        assertThat(zoned(daily, Instant.parse("2027-10-30T12:00:00Z"), 2, berlin))
                .containsExactly("2027-10-31T02:30+02:00[Europe/Berlin]", "2027-11-01T02:30+01:00[Europe/Berlin]");

        ScheduleRules.Rule hourly = compile(ScheduleKind.HOURLY, 1, 30, null, null, null, null, "Europe/Berlin", NOW);
        assertThat(zoned(hourly, Instant.parse("2027-10-30T23:00:00Z"), 4, berlin))
                .containsExactly(
                        "2027-10-31T01:30+02:00[Europe/Berlin]",
                        "2027-10-31T02:30+02:00[Europe/Berlin]",
                        "2027-10-31T03:30+01:00[Europe/Berlin]",
                        "2027-10-31T04:30+01:00[Europe/Berlin]");

        // From inside the repeated hour (02:10, the second time), times of that hour already came once.
        ScheduleRules.Rule tenMinutes =
                compile(ScheduleKind.CRON, null, null, null, null, null, "*/10 * * * *", "Europe/Berlin", NOW);
        assertThat(tenMinutes.next(Instant.parse("2027-10-31T01:10:00Z")))
                .isEqualTo(Instant.parse("2027-10-31T02:00:00Z"));
    }

    @Test
    void problemsAreReportedByField() {
        assertThat(errors(ScheduleKind.HOURLY, 5, 75, null, null, null, null, "Mars/Olympus"))
                .containsOnlyKeys("everyHours", "minute", "timeZone")
                .containsEntry("minute", "Choose a minute from 0 to 59");
        assertThat(errors(null, null, null, null, null, null, null, "UTC")).containsOnlyKeys("kind");
        assertThat(errors(ScheduleKind.DAILY, null, null, "25:00", null, null, null, "UTC"))
                .containsEntry("time", "Give the time as HH:mm, for example 02:30");
        assertThat(errors(ScheduleKind.DAILY, null, null, " ", null, null, null, "UTC"))
                .containsOnlyKeys("time");
        assertThat(errors(ScheduleKind.WEEKLY, null, null, "07:00", List.of(), null, null, "UTC"))
                .containsEntry("days", "Choose at least one day of the week");
        assertThat(errors(ScheduleKind.WEEKLY, null, null, "07:00", List.of("MON", "FUNDAY"), null, null, "UTC"))
                .containsOnlyKeys("days");
        assertThat(errors(ScheduleKind.MONTHLY, null, null, "07:00", null, 31, null, "UTC"))
                .containsOnlyKeys("dayOfMonth");
        assertThat(errors(ScheduleKind.MONTHLY, null, null, "07:00", null, 0, null, "UTC"))
                .containsOnlyKeys("dayOfMonth");
        assertThat(errors(ScheduleKind.CRON, null, null, null, null, null, "", "UTC"))
                .containsOnlyKeys("cron");
        assertThat(errors(ScheduleKind.CRON, null, null, null, null, null, "1 2 3", "UTC"))
                .containsOnlyKeys("cron");
        assertThat(errors(ScheduleKind.CRON, null, null, null, null, null, "61 * * * *", "UTC")
                        .get("cron"))
                .startsWith("This is not a valid rule");
        assertThat(errors(ScheduleKind.CRON, null, null, null, null, null, "0 0 30 2 *", "UTC"))
                .containsEntry("cron", "This rule never comes due");
        assertThat(errors(ScheduleKind.CRON, null, null, null, null, null, "* * * * * *", "UTC"))
                .containsEntry("cron", "A migration can run at most once a minute");
        assertThat(errors(ScheduleKind.CRON, null, null, null, null, null, "* * * * *", "UTC"))
                .isEmpty();
    }

    // ------------------------------------------------------------------ helpers

    private static ScheduleRules.Rule compile(
            ScheduleKind kind,
            Integer everyHours,
            Integer minute,
            String time,
            List<String> days,
            Integer dayOfMonth,
            String cron,
            String zone,
            Instant now) {
        Map<String, String> errors = new LinkedHashMap<>();
        ScheduleRules.Rule rule =
                ScheduleRules.compile(kind, everyHours, minute, time, days, dayOfMonth, cron, zone, now, errors);
        assertThat(errors).isEmpty();
        assertThat(rule).isNotNull();
        return rule;
    }

    private static Map<String, String> errors(
            ScheduleKind kind,
            Integer everyHours,
            Integer minute,
            String time,
            List<String> days,
            Integer dayOfMonth,
            String cron,
            String zone) {
        Map<String, String> errors = new LinkedHashMap<>();
        ScheduleRules.Rule rule =
                ScheduleRules.compile(kind, everyHours, minute, time, days, dayOfMonth, cron, zone, NOW, errors);
        assertThat(rule == null).isEqualTo(!errors.isEmpty());
        return errors;
    }

    private static List<String> times(ScheduleRules.Rule rule, Instant after, int count) {
        return rule.upcoming(after, count).stream()
                .map(t -> t.toInstant().toString())
                .toList();
    }

    private static List<String> zoned(ScheduleRules.Rule rule, Instant after, int count, ZoneId zone) {
        return rule.upcoming(after, count).stream()
                .map(t -> t.withZoneSameInstant(zone))
                .map(ZonedDateTime::toString)
                .toList();
    }
}
