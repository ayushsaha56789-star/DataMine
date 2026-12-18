package com.datamine.migration.service;

import com.datamine.common.security.CurrentUser;
import com.datamine.common.security.Permission;
import com.datamine.common.web.ApiException;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.dto.MigrationDtos.BulkAction;
import com.datamine.migration.dto.MigrationDtos.BulkItem;
import com.datamine.migration.dto.MigrationDtos.BulkRequest;
import com.datamine.migration.dto.MigrationDtos.BulkResult;
import com.datamine.migration.repository.MigrationRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * One action on several migrations. Each is started, resumed, stopped or deleted exactly as through its own
 * endpoint (the same checks, the same audit entry), one after the other, and gets its own result: a migration that
 * cannot be changed does not hold up the others.
 */
@Service
public class MigrationBulk {

    private static final Logger log = LoggerFactory.getLogger(MigrationBulk.class);

    private final MigrationService migrations;
    private final MigrationRepository repository;

    public MigrationBulk(MigrationService migrations, MigrationRepository repository) {
        this.migrations = migrations;
        this.repository = repository;
    }

    public BulkResult apply(BulkRequest request) {
        BulkAction action = request.action();
        boolean runs = action == BulkAction.START || action == BulkAction.RESUME;
        if (runs && !CurrentUser.has(Permission.CONNECTION_USE)) {
            throw ApiException.forbidden(
                    "Starting or resuming migrations also needs the permission to use connections");
        }
        List<BulkItem> results = new ArrayList<>();
        for (Long id : new LinkedHashSet<>(request.ids())) results.add(one(action, id));
        int succeeded = (int) results.stream().filter(BulkItem::ok).count();
        return new BulkResult(action, succeeded, results.size() - succeeded, results);
    }

    private BulkItem one(BulkAction action, Long id) {
        String name = repository.nameOf(id).orElse(null);
        try {
            MigrationStatus after = switch (action) {
                case START -> migrations.start(id).status();
                case RESUME -> migrations.restart(id).status();
                case STOP -> migrations.stop(id).status();
                case DELETE -> {
                    migrations.delete(id);
                    yield null;
                }
            };
            return new BulkItem(id, name, true, after, null);
        } catch (ApiException e) {
            return new BulkItem(id, name, false, repository.statusOf(id).orElse(null), e.getMessage());
        } catch (RuntimeException e) {
            log.warn("{} of migration {} failed", action, id, e);
            return new BulkItem(
                    id, name, false, repository.statusOf(id).orElse(null), "It could not be done: " + e.getMessage());
        }
    }
}
