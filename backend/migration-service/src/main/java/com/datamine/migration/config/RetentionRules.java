package com.datamine.migration.config;

import com.datamine.common.retention.RetentionRule;
import com.datamine.common.retention.Rows;
import com.datamine.common.retention.Rows.Child;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * What migration-service removes once it is old (datamine-common's retention). Migrations, schedules and webhooks
 * themselves stay; so does each migration's last run and last data compare, however old.
 */
@Configuration(proxyBeanMethods = false)
public class RetentionRules {

    /** DATAMINE_KEEP_LOGS, 90 days. */
    @Bean
    RetentionRule logRetention() {
        return RetentionRule.of("logs", "Migration logs", Rows.of("migration_log", "id", "logged_at < ?"));
    }

    /** DATAMINE_KEEP_RUNS, 365 days: run history and data compare results, but a migration's last of each. */
    @Bean
    RetentionRule runRetention() {
        return RetentionRule.of(
                "runs",
                "Run history and data compares",
                Rows.of(
                        "migration_run",
                        "id",
                        "ended_at < ? and id not in (select max(id) from migration_run group by migration_id)"),
                Rows.of(
                                "comparison",
                                "id",
                                "ended_at < ? and id not in (select max(id) from comparison group by migration_id)")
                        .with(Child.of("comparison_table", "comparison_id")));
    }

    /**
     * DATAMINE_KEEP_BATCH, 30 days: Spring Batch's records of finished jobs, each job instance whole, once every
     * one of its executions ended before the cutoff. Never a migration's current one: a stopped or failed run
     * restarts from it.
     */
    @Bean
    RetentionRule batchRetention() {
        return RetentionRule.of(
                "batch",
                "Spring Batch records",
                Rows.of(
                                "BATCH_JOB_INSTANCE",
                                "JOB_INSTANCE_ID",
                                "JOB_INSTANCE_ID in (select JOB_INSTANCE_ID from BATCH_JOB_EXECUTION"
                                        + " group by JOB_INSTANCE_ID"
                                        + " having max(END_TIME) < ? and count(*) = count(END_TIME))"
                                        + " and JOB_INSTANCE_ID not in (select e.JOB_INSTANCE_ID"
                                        + " from BATCH_JOB_EXECUTION e"
                                        + " join migration m on m.job_execution_id = e.JOB_EXECUTION_ID)")
                        .inLocalTime()
                        .with(Child.of(
                                "BATCH_JOB_EXECUTION",
                                "JOB_INSTANCE_ID",
                                "JOB_EXECUTION_ID",
                                Child.of("BATCH_JOB_EXECUTION_PARAMS", "JOB_EXECUTION_ID"),
                                Child.of("BATCH_JOB_EXECUTION_CONTEXT", "JOB_EXECUTION_ID"),
                                Child.of(
                                        "BATCH_STEP_EXECUTION",
                                        "JOB_EXECUTION_ID",
                                        "STEP_EXECUTION_ID",
                                        Child.of("BATCH_STEP_EXECUTION_CONTEXT", "STEP_EXECUTION_ID")))));
    }

    /** DATAMINE_KEEP_DELIVERIES, 30 days: webhook deliveries that were delivered or given up, never waiting ones. */
    @Bean
    RetentionRule deliveryRetention() {
        return RetentionRule.of(
                "deliveries",
                "Webhook deliveries",
                Rows.of("webhook_delivery", "id", "created_at < ? and status in ('DELIVERED', 'FAILED')"));
    }

    /** DATAMINE_KEEP_NOTIFICATIONS, 90 days: the bell's notifications, read or not. */
    @Bean
    RetentionRule notificationRetention() {
        return RetentionRule.of("notifications", "Notifications", Rows.of("notification", "id", "created_at < ?"));
    }
}
