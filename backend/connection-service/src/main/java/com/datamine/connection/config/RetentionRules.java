package com.datamine.connection.config;

import com.datamine.common.retention.RetentionRule;
import com.datamine.common.retention.Rows;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** What connection-service removes once it is old (datamine-common's retention). Saved queries stay. */
@Configuration(proxyBeanMethods = false)
public class RetentionRules {

    /** DATAMINE_KEEP_QUERIES, 90 days: the SQL workspace's history. */
    @Bean
    RetentionRule queryRetention() {
        return RetentionRule.of("queries", "SQL workspace history", Rows.of("query_run", "id", "ran_at < ?"));
    }
}
