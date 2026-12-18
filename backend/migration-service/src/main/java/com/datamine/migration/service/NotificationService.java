package com.datamine.migration.service;

import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.common.web.PageResponse;
import com.datamine.migration.domain.MigrationWatch;
import com.datamine.migration.domain.Notification;
import com.datamine.migration.dto.NotifyDtos.NotificationDto;
import com.datamine.migration.dto.NotifyDtos.NotificationSummary;
import com.datamine.migration.dto.NotifyDtos.WatchDto;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.NotificationRepository;
import com.datamine.migration.repository.WatchRepository;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/** The signed-in user's messages (the bell) and the migrations they watch. Nobody reads anyone else's messages. */
@Service
public class NotificationService {

    private final NotificationRepository notifications;
    private final WatchRepository watches;
    private final MigrationRepository migrations;
    private final Clock clock;

    public NotificationService(
            NotificationRepository notifications,
            WatchRepository watches,
            MigrationRepository migrations,
            Clock clock) {
        this.notifications = notifications;
        this.watches = watches;
        this.migrations = migrations;
        this.clock = clock;
    }

    /** Newest first; {@code unread} keeps only the unread ones. */
    @Transactional(readOnly = true)
    public PageResponse<NotificationDto> list(boolean unread, Integer page, Integer size) {
        String me = me();
        Pageable p = PageResponse.request(page, size, Sort.unsorted());
        Page<Notification> found = unread
                ? notifications.findByRecipientAndReadAtIsNullOrderByIdDesc(me, p)
                : notifications.findByRecipientOrderByIdDesc(me, p);
        return PageResponse.of(found, NotificationService::dto);
    }

    @Transactional(readOnly = true)
    public NotificationSummary summary() {
        String me = me();
        return new NotificationSummary(
                notifications.countByRecipientAndReadAtIsNull(me),
                notifications
                        .findFirstByRecipientOrderByIdDesc(me)
                        .map(Notification::getId)
                        .orElse(null));
    }

    @Transactional
    public NotificationDto read(Long id) {
        Notification n = mine(id);
        n.markRead(clock.instant());
        return dto(n);
    }

    /** Marks every unread message read; returns how many. */
    public int readAll() {
        return notifications.readAll(me(), clock.instant());
    }

    @Transactional
    public void delete(Long id) {
        notifications.delete(mine(id));
    }

    /** Starts or stops watching a migration: watchers get a message whenever a run of it ends. */
    public WatchDto watch(Long migrationId, boolean watch) {
        if (!migrations.existsById(migrationId)) throw ApiException.notFound("Migration", migrationId);
        String me = me();
        if (!watch) {
            watches.unwatch(migrationId, me);
        } else if (!watches.existsByMigrationIdAndUsername(migrationId, me)) {
            try {
                watches.save(new MigrationWatch(migrationId, me, clock.instant()));
            } catch (DataIntegrityViolationException twoClicks) {
                // the same user clicked twice at once: the other request saved it
            }
        }
        return new WatchDto(
                watches.existsByMigrationIdAndUsername(migrationId, me), (int) watches.countByMigrationId(migrationId));
    }

    private Notification mine(Long id) {
        return notifications.findByIdAndRecipient(id, me()).orElseThrow(() -> ApiException.notFound("Message", id));
    }

    private static String me() {
        String me = CurrentUser.username();
        if (me == null) throw ApiException.unauthorized("Sign in first");
        return me;
    }

    static NotificationDto dto(Notification n) {
        return new NotificationDto(
                n.getId(),
                n.getType(),
                n.getLevel(),
                n.getTitle(),
                n.getMessage(),
                n.getMigrationId(),
                n.getRun(),
                n.getCreatedAt(),
                n.getReadAt() != null);
    }
}
