package com.datamine.schema.config;

import com.datamine.common.retention.RetentionRule;
import com.datamine.common.retention.Rows;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** What schema-service removes once it is old (datamine-common's retention). Custom type rules stay. */
@Configuration(proxyBeanMethods = false)
public class RetentionRules {

    /** DATAMINE_KEEP_RUNS, 365 days: applied schema syncs, with their statements. */
    @Bean
    RetentionRule syncRunRetention() {
        return RetentionRule.of(
                "runs",
                "Schema sync history",
                Rows.of("sync_run", "id", "started_at < ?").with(Rows.Child.of("sync_run_statement", "run_id")));
    }
}
