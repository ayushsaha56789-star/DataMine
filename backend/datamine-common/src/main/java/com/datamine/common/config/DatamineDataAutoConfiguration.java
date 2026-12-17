package com.datamine.common.config;

import com.datamine.common.data.EnumColumnUpkeep;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;

import javax.sql.DataSource;

/** Upkeep of the service's own database, for every service that has one. */
@AutoConfiguration(
        afterName = {
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
            "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration"
        })
@ConditionalOnBean(DataSource.class)
public class DatamineDataAutoConfiguration {

    /** A database created by an earlier version accepts the enum values added since (see the class). */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(name = "datamine.enum-upkeep.enabled", havingValue = "true", matchIfMissing = true)
    public EnumColumnUpkeep enumColumnUpkeep(DataSource dataSource) {
        return new EnumColumnUpkeep(dataSource);
    }
}
