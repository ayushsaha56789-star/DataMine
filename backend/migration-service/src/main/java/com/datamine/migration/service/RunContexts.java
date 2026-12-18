package com.datamine.migration.service;

import com.datamine.common.client.ConnectionCredentials;
import com.datamine.common.client.ConnectionDirectory;
import com.datamine.common.web.ApiException;
import com.datamine.migration.batch.RunContext;
import com.datamine.migration.batch.TaskSnapshot;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.RunTrigger;

import org.springframework.http.HttpStatus;

import java.util.List;

/** Builds what a job or a data compare needs from a migration: its tables and settings with live credentials. */
final class RunContexts {

    private RunContexts() {}

    /** The credentials of a connection the migration uses, fetched for the signed-in user. */
    static ConnectionCredentials credentials(ConnectionDirectory directory, String connectionId) {
        try {
            return directory.get(connectionId);
        } catch (ApiException e) {
            if (e.status() == HttpStatus.NOT_FOUND) {
                throw ApiException.conflict("Connection " + connectionId + " used by this migration no longer exists;"
                        + " create a new migration");
            }
            throw e;
        }
    }

    /** @param startedBy who the work runs for (shown in its log and history) */
    static RunContext of(
            Migration m,
            ConnectionCredentials source,
            ConnectionCredentials target,
            RuleClient.Rules rules,
            RunTrigger trigger,
            String startedBy,
            SpecJson json) {
        List<TaskSnapshot> tables = m.getTables().stream()
                .map(t -> new TaskSnapshot(
                        t.getId(),
                        t.getSourceTable(),
                        t.getTargetTable(),
                        t.getWhereClause(),
                        t.getRowLimit(),
                        json.columns(t.getColumnsJson()),
                        json.computed(t.getComputedJson()),
                        t.isLargeColumns(),
                        t.getIncrementalColumn(),
                        t.getLastMark()))
                .toList();
        return new RunContext(
                m.getId(),
                m.getName(),
                m.getRun(),
                m.getAttempt(),
                startedBy,
                trigger,
                source,
                target,
                m.getSourceSchema(),
                m.getTargetSchema(),
                m.getOptions(),
                rules.rules(),
                rules.available(),
                tables);
    }
}
