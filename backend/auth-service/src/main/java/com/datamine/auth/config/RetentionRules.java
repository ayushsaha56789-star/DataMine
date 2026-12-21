package com.datamine.auth.config;

import com.datamine.common.retention.RetentionRule;
import com.datamine.common.retention.Rows;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * What auth-service removes once it is old (datamine-common's retention). Ended sessions and old sign-in waits
 * need no rule: {@code SessionService} and {@code SignInThrottle} remove them within minutes.
 */
@Configuration(proxyBeanMethods = false)
public class RetentionRules {

    /** DATAMINE_KEEP_AUDIT, 365 days. */
    @Bean
    RetentionRule auditRetention() {
        return RetentionRule.of("audit", "Audit trail", Rows.of("audit_event", "id", "occurred_at < ?"));
    }
}
