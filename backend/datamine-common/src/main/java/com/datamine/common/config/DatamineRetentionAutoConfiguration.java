package com.datamine.common.config;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.backup.BackupController;
import com.datamine.common.backup.H2Backup;
import com.datamine.common.retention.Retention;
import com.datamine.common.retention.RetentionController;
import com.datamine.common.retention.RetentionRule;
import com.datamine.common.retention.RetentionSettings;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Clock;

/**
 * Retention (the nightly clean-up of old records, each service's rules being {@link RetentionRule} beans) and the
 * online backup of a service's own H2 database, in every service with a database.
 */
@AutoConfiguration(afterName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
@ConditionalOnBean(DataSource.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class DatamineRetentionAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public Retention retention(
            DataSource dataSource,
            ObjectProvider<RetentionRule> rules,
            Environment environment,
            ObjectProvider<AuditLogger> audit,
            ObjectProvider<MeterRegistry> meters,
            @Value("${spring.application.name}") String service) {
        var list = rules.orderedStream().toList();
        Retention retention = new Retention(
                dataSource,
                list,
                RetentionSettings.from(environment, list),
                service,
                audit::getIfAvailable,
                Clock.systemUTC());
        MeterRegistry registry = meters.getIfAvailable();
        return registry == null ? retention : retention.countedIn(registry);
    }

    @Bean
    @ConditionalOnProperty("datamine.retention.api")
    public RetentionController retentionController(Retention retention) {
        return new RetentionController(retention);
    }

    @Bean
    @ConditionalOnMissingBean
    public H2Backup h2Backup(
            DataSource dataSource,
            ObjectProvider<AuditLogger> audit,
            @Value("${datamine.backup.dir:./.runtime/backups}") String dir,
            @Value("${spring.application.name}") String service,
            @Value("${spring.datasource.username:sa}") String username,
            @Value("${spring.datasource.password:}") String password) {
        return new H2Backup(dataSource, Path.of(dir), service, audit::getIfAvailable, username, password);
    }

    @Bean
    public BackupController backupController(H2Backup backup) {
        return new BackupController(backup);
    }
}
