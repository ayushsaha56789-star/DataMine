package com.datamine.common.config;

import com.datamine.common.data.OpenEnumColumns;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;

import javax.sql.DataSource;

/**
 * The parts of a service's own database that every service shares. The tables themselves come from each service's
 * Flyway scripts ({@code db/migration/h2} and {@code db/migration/postgresql}); Spring Boot gives Flyway the
 * {@code JavaMigration} beans defined here as well.
 */
@AutoConfiguration(
        afterName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        beforeName = "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration")
@ConditionalOnBean(DataSource.class)
@ConditionalOnClass(name = "org.flywaydb.core.Flyway")
public class DatamineDataAutoConfiguration {

    /** Migration 1.1 of every service: enum columns of a database made by 1.0 accept values added later. */
    @Bean
    public OpenEnumColumns openEnumColumns() {
        return new OpenEnumColumns();
    }
}
