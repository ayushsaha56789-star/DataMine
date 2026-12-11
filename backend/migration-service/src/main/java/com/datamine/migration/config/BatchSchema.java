package com.datamine.migration.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Locale;

/**
 * Creates Spring Batch's tables in the service database when they are missing. Spring Batch's scripts are plain
 * CREATE TABLE statements, so running them on every start (Boot's default for H2) would fail on a database that
 * already has them.
 */
@Component
public class BatchSchema implements InitializingBean {

    private static final Logger log = LoggerFactory.getLogger(BatchSchema.class);

    private final DataSource dataSource;

    public BatchSchema(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterPropertiesSet() throws SQLException {
        String script;
        try (Connection c = dataSource.getConnection()) {
            DatabaseMetaData md = c.getMetaData();
            if (exists(md, "BATCH_JOB_INSTANCE") || exists(md, "batch_job_instance")) return;
            String product = md.getDatabaseProductName().toLowerCase(Locale.ROOT);
            if (product.contains("postgres")) script = "schema-postgresql.sql";
            else if (product.contains("h2")) script = "schema-h2.sql";
            else throw new IllegalStateException("Unsupported database for Spring Batch tables: " + product);
        }
        new ResourceDatabasePopulator(new ClassPathResource("org/springframework/batch/core/" + script))
                .execute(dataSource);
        log.info("Created the Spring Batch tables ({})", script);
    }

    private static boolean exists(DatabaseMetaData md, String table) throws SQLException {
        try (ResultSet rs = md.getTables(null, null, table, new String[] {"TABLE"})) {
            return rs.next();
        }
    }
}
