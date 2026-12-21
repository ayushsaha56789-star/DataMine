package com.datamine.migration.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;

/**
 * When a migration runs by itself. The rule is kept as entered (for editing) and as the cron expression it compiles
 * to (for computing the next times). Runs start as the {@code owner}, the user who saved the schedule last, with
 * that user's permissions at the moment of the run.
 */
@Entity
@Table(
        name = "migration_schedule",
        uniqueConstraints = @UniqueConstraint(name = "uq_schedule_migration", columnNames = "migrationId"))
public class MigrationSchedule {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Long migrationId;

    private boolean enabled;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private ScheduleKind kind;

    private Integer everyHours;

    @Column(name = "minute_of_hour")
    private Integer minute;

    /** HH:mm. */
    @Column(name = "time_of_day", length = 5)
    private String time;

    /** MON,TUE,... */
    @Column(length = 40)
    private String days;

    /** 1 to 28, or -1 for the last day of the month. */
    private Integer dayOfMonth;

    /** The rule as the user wrote it (kind CRON). */
    @Column(length = 120)
    private String cronInput;

    /** The compiled six-field cron expression (seconds first). */
    @Column(nullable = false, length = 120)
    private String cron;

    @Column(nullable = false, length = 64)
    private String timeZone;

    @Column(nullable = false, length = 100)
    private String owner;

    /** Null while the schedule is off. */
    private Instant nextRunAt;

    private Instant lastRunAt;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(length = 20)
    private ScheduleResult lastResult;

    @Column(length = 1000)
    private String lastMessage;

    /** Why DataMine switched the schedule off (its owner can no longer run it); null otherwise. */
    @Column(length = 500)
    private String pausedReason;

    /** Since when a due run has been waiting for another service to answer; null when nothing waits. */
    private Instant retryingSince;

    /** Due times in a row that could not start a run. */
    @ColumnDefault("0")
    private int failuresInRow;

    @Column(nullable = false, length = 100)
    private String updatedBy;

    @Column(nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected MigrationSchedule() {}

    public MigrationSchedule(Long migrationId) {
        this.migrationId = migrationId;
    }

    /** Saves a new rule; whoever saves becomes the owner. */
    public void define(
            boolean enabled,
            ScheduleKind kind,
            Integer everyHours,
            Integer minute,
            String time,
            String days,
            Integer dayOfMonth,
            String cronInput,
            String cron,
            String timeZone,
            String user,
            Instant now,
            Instant nextRunAt) {
        this.enabled = enabled;
        this.kind = kind;
        this.everyHours = everyHours;
        this.minute = minute;
        this.time = time;
        this.days = days;
        this.dayOfMonth = dayOfMonth;
        this.cronInput = cronInput;
        this.cron = cron;
        this.timeZone = timeZone;
        this.owner = user;
        this.updatedBy = user;
        this.updatedAt = now;
        this.nextRunAt = enabled ? nextRunAt : null;
        this.pausedReason = null;
        this.retryingSince = null;
        this.failuresInRow = 0;
    }

    /** A due time was handled: started, skipped or not started. */
    public void handled(ScheduleResult result, String message, Instant at, Instant next) {
        this.lastResult = result;
        this.lastMessage = message == null || message.length() <= 990 ? message : message.substring(0, 990) + "…";
        this.lastRunAt = at;
        this.nextRunAt = enabled ? next : null;
        this.retryingSince = null;
        this.failuresInRow = result == ScheduleResult.NOT_STARTED ? failuresInRow + 1 : 0;
    }

    /** The owner can no longer run it: DataMine switches the schedule off until someone saves it again. */
    public void pause(String reason, Instant at) {
        handled(ScheduleResult.NOT_STARTED, reason, at, null);
        this.enabled = false;
        this.nextRunAt = null;
        this.pausedReason = reason.length() <= 490 ? reason : reason.substring(0, 490) + "…";
    }

    /** Another service did not answer; the due run is tried again on the next check. */
    public void retrying(String message, Instant at) {
        if (retryingSince == null) retryingSince = at;
        this.lastMessage = message == null || message.length() <= 990 ? message : message.substring(0, 990) + "…";
    }

    public Long getId() {
        return id;
    }

    public Long getMigrationId() {
        return migrationId;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public ScheduleKind getKind() {
        return kind;
    }

    public Integer getEveryHours() {
        return everyHours;
    }

    public Integer getMinute() {
        return minute;
    }

    public String getTime() {
        return time;
    }

    public String getDays() {
        return days;
    }

    public Integer getDayOfMonth() {
        return dayOfMonth;
    }

    public String getCronInput() {
        return cronInput;
    }

    public String getCron() {
        return cron;
    }

    public String getTimeZone() {
        return timeZone;
    }

    public String getOwner() {
        return owner;
    }

    public Instant getNextRunAt() {
        return nextRunAt;
    }

    public Instant getLastRunAt() {
        return lastRunAt;
    }

    public ScheduleResult getLastResult() {
        return lastResult;
    }

    public String getLastMessage() {
        return lastMessage;
    }

    public String getPausedReason() {
        return pausedReason;
    }

    public Instant getRetryingSince() {
        return retryingSince;
    }

    public int getFailuresInRow() {
        return failuresInRow;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
