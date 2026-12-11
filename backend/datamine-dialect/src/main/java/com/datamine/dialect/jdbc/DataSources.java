package com.datamine.dialect.jdbc;

import com.datamine.dialect.ConnectionSpec;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/** Creates Hikari pools for source and target databases. The caller owns and closes the pool. */
public final class DataSources {

    private DataSources() {}

    /**
     * @param autoCommit false for readers that stream with cursors (PostgreSQL needs it for fetch size to work)
     */
    public static HikariDataSource create(ConnectionSpec spec, String poolName, int maxPoolSize, boolean autoCommit) {
        DriverPropertyPolicy.enforce(spec);
        HikariConfig config = new HikariConfig();
        config.setPoolName(poolName);
        config.setJdbcUrl(JdbcUrls.build(spec));
        config.setDriverClassName(spec.type().driverClass());
        config.setUsername(spec.username());
        config.setPassword(spec.password());
        config.setMaximumPoolSize(Math.max(1, maxPoolSize));
        config.setMinimumIdle(0);
        config.setAutoCommit(autoCommit);
        config.setConnectionTimeout(20_000);
        config.setIdleTimeout(60_000);
        config.setMaxLifetime(30 * 60_000);
        config.setInitializationFailTimeout(-1);
        config.setDataSourceProperties(DriverProperties.forSpec(spec, 15));
        return new HikariDataSource(config);
    }
}
