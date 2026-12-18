package com.datamine.migration.web;

import com.datamine.common.web.PageResponse;
import com.datamine.dialect.transform.TransformType;
import com.datamine.migration.dto.MigrationDtos.BulkRequest;
import com.datamine.migration.dto.MigrationDtos.BulkResult;
import com.datamine.migration.dto.MigrationDtos.LogDto;
import com.datamine.migration.dto.MigrationDtos.MigrationDetail;
import com.datamine.migration.dto.MigrationDtos.MigrationRequest;
import com.datamine.migration.dto.MigrationDtos.MigrationSummary;
import com.datamine.migration.dto.MigrationDtos.PreviewRequest;
import com.datamine.migration.dto.MigrationDtos.PreviewResponse;
import com.datamine.migration.dto.MigrationDtos.RunDto;
import com.datamine.migration.dto.MigrationDtos.ScheduleDto;
import com.datamine.migration.dto.MigrationDtos.ScheduleItem;
import com.datamine.migration.dto.MigrationDtos.SchedulePreview;
import com.datamine.migration.dto.MigrationDtos.ScheduleRequest;
import com.datamine.migration.dto.MigrationDtos.StatsDto;
import com.datamine.migration.dto.MigrationDtos.TransformTypeDto;
import com.datamine.migration.dto.NotifyDtos.WatchDto;
import com.datamine.migration.service.MigrationBulk;
import com.datamine.migration.service.MigrationService;
import com.datamine.migration.service.NotificationService;
import com.datamine.migration.service.PreviewService;
import com.datamine.migration.service.ScheduleService;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Arrays;
import java.util.List;

/**
 * Migrations. Reading needs MIGRATION_READ; creating, starting, stopping, resuming and deleting need MIGRATION_RUN,
 * and anything that opens a connection also CONNECTION_USE.
 */
@RestController
@RequestMapping("/api/migrations")
public class MigrationController {

    private static final String CAN_READ = "hasAuthority('MIGRATION_READ')";
    private static final String CAN_RUN = "hasAuthority('MIGRATION_RUN')";
    private static final String CAN_RUN_AND_USE = "hasAuthority('MIGRATION_RUN') and hasAuthority('CONNECTION_USE')";

    private final MigrationService migrations;
    private final PreviewService previews;
    private final ScheduleService schedules;
    private final NotificationService notifications;
    private final MigrationBulk bulk;

    public MigrationController(
            MigrationService migrations,
            PreviewService previews,
            ScheduleService schedules,
            NotificationService notifications,
            MigrationBulk bulk) {
        this.migrations = migrations;
        this.previews = previews;
        this.schedules = schedules;
        this.notifications = notifications;
        this.bulk = bulk;
    }

    @GetMapping
    @PreAuthorize(CAN_READ)
    public PageResponse<MigrationSummary> list(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String engine,
            @RequestParam(required = false) String connection,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return migrations.list(status, search, engine, connection, page, size);
    }

    @GetMapping("/stats")
    @PreAuthorize(CAN_READ)
    public StatsDto stats() {
        return migrations.stats();
    }

    /** The transform catalogue the UI builds its forms from. */
    @GetMapping("/transforms")
    @PreAuthorize(CAN_READ)
    public List<TransformTypeDto> transforms() {
        return Arrays.stream(TransformType.values())
                .map(t -> new TransformTypeDto(
                        t.name(), t.label(), t.category(), t.description(), t.outputType(), t.params()))
                .toList();
    }

    @PostMapping("/preview")
    @PreAuthorize("hasAuthority('MIGRATION_READ') and hasAuthority('CONNECTION_USE')")
    public PreviewResponse preview(@Valid @RequestBody PreviewRequest request) {
        return previews.preview(request);
    }

    @GetMapping("/{id}")
    @PreAuthorize(CAN_READ)
    public MigrationDetail get(@PathVariable Long id) {
        return migrations.get(id);
    }

    @PostMapping
    @PreAuthorize(CAN_RUN_AND_USE)
    @ResponseStatus(HttpStatus.CREATED)
    public MigrationDetail create(@Valid @RequestBody MigrationRequest request) {
        return migrations.create(request);
    }

    /** One action on several migrations, each as through its own endpoint, with a result per migration. */
    @PostMapping("/bulk")
    @PreAuthorize(CAN_RUN)
    public BulkResult bulk(@Valid @RequestBody BulkRequest request) {
        return bulk.apply(request);
    }

    @PostMapping("/{id}/start")
    @PreAuthorize(CAN_RUN_AND_USE)
    public MigrationDetail start(@PathVariable Long id) {
        return migrations.start(id);
    }

    @PostMapping("/{id}/stop")
    @PreAuthorize(CAN_RUN)
    public MigrationDetail stop(@PathVariable Long id) {
        return migrations.stop(id);
    }

    @PostMapping("/{id}/restart")
    @PreAuthorize(CAN_RUN_AND_USE)
    public MigrationDetail restart(@PathVariable Long id) {
        return migrations.restart(id);
    }

    /** The next run of the incremental copies reads every row again (only one table with {@code tableId}). */
    @PostMapping("/{id}/reset-incremental")
    @PreAuthorize(CAN_RUN)
    public MigrationDetail resetIncremental(@PathVariable Long id, @RequestParam(required = false) Long tableId) {
        return migrations.resetIncremental(id, tableId);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(CAN_RUN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        migrations.delete(id);
    }

    @GetMapping("/{id}/runs")
    @PreAuthorize(CAN_READ)
    public PageResponse<RunDto> runs(
            @PathVariable Long id,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return migrations.runs(id, page, size);
    }

    /** Every schedule (the schedules page). */
    @GetMapping("/schedules")
    @PreAuthorize(CAN_READ)
    public List<ScheduleItem> schedules() {
        return schedules.list();
    }

    /** The rule as a sentence and its next five times, without saving anything. */
    @PostMapping("/schedules/preview")
    @PreAuthorize(CAN_READ)
    public SchedulePreview previewSchedule(@RequestBody ScheduleRequest request) {
        return schedules.preview(request);
    }

    /** Adds or changes the migration's schedule; whoever saves it becomes its owner (runs start as them). */
    @PutMapping("/{id}/schedule")
    @PreAuthorize(CAN_RUN_AND_USE)
    public ScheduleDto saveSchedule(@PathVariable Long id, @RequestBody ScheduleRequest request) {
        return schedules.save(id, request);
    }

    @DeleteMapping("/{id}/schedule")
    @PreAuthorize(CAN_RUN)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSchedule(@PathVariable Long id) {
        schedules.delete(id);
    }

    /** Starts watching: a message whenever a run of this migration ends. */
    @PutMapping("/{id}/watch")
    @PreAuthorize(CAN_READ)
    public WatchDto watch(@PathVariable Long id) {
        return notifications.watch(id, true);
    }

    @DeleteMapping("/{id}/watch")
    @PreAuthorize(CAN_READ)
    public WatchDto unwatch(@PathVariable Long id) {
        return notifications.watch(id, false);
    }

    @GetMapping("/{id}/logs")
    @PreAuthorize(CAN_READ)
    public List<LogDto> logs(@PathVariable Long id, @RequestParam(required = false) Long afterId) {
        return migrations.logs(id, afterId);
    }
}
