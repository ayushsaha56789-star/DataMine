package com.datamine.migration.service;

import com.datamine.migration.domain.LogLevel;
import com.datamine.migration.domain.MigrationLog;
import com.datamine.migration.repository.MigrationLogRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Clock;

/** Writes a migration's log (shown live in the UI) and mirrors it to the service log. Never throws. */
@Component
public class MigrationLogger {

    private static final Logger log = LoggerFactory.getLogger(MigrationLogger.class);

    private final MigrationLogRepository logs;
    private final Clock clock;

    public MigrationLogger(MigrationLogRepository logs, Clock clock) {
        this.logs = logs;
        this.clock = clock;
    }

    public void info(long migrationId, String table, String message) {
        write(migrationId, LogLevel.INFO, table, message);
    }

    public void warn(long migrationId, String table, String message) {
        write(migrationId, LogLevel.WARN, table, message);
    }

    public void error(long migrationId, String table, String message) {
        write(migrationId, LogLevel.ERROR, table, message);
    }

    private void write(long migrationId, LogLevel level, String table, String message) {
        String line = "Migration " + migrationId + (table == null ? "" : " [" + table + "]") + ": " + message;
        switch (level) {
            case INFO -> log.info(line);
            case WARN -> log.warn(line);
            case ERROR -> log.error(line);
        }
        try {
            logs.save(new MigrationLog(migrationId, clock.instant(), level, table, message));
        } catch (RuntimeException e) {
            log.warn("Could not store a log line of migration {}: {}", migrationId, e.toString());
        }
    }
}
