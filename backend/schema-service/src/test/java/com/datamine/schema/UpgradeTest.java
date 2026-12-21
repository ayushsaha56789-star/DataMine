package com.datamine.schema;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.datamine.common.data.OldDatabase;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.sync.ExistingTableStrategy;
import com.datamine.schema.domain.ApplyPhase;
import com.datamine.schema.domain.MappingRule;
import com.datamine.schema.domain.RunStatus;
import com.datamine.schema.domain.SyncRun;
import com.datamine.schema.domain.SyncRunStatement;
import com.datamine.schema.repository.MappingRuleRepository;
import com.datamine.schema.repository.SyncRunRepository;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;

/**
 * Databases made by DataMine 1.0.1 and 1.1.0 (their tables as Hibernate made them, see OldDatabase) are brought up to
 * date when the service starts, and keep their rows.
 */
class UpgradeTest {

    @TempDir
    Path dataDir;

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    void anH2DatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.h2(dataDir, "schema", version)) {
            upgrades(db);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    @EnabledIfEnvironmentVariable(named = OldDatabase.PG_HOST, matches = ".+")
    void aPostgresqlDatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.postgresql("schema", version)) {
            upgrades(db);
        }
    }

    private static void upgrades(OldDatabase db) {
        try (ConfigurableApplicationContext app = db.start(SchemaServiceApplication.class)) {
            JdbcTemplate jdbc = new JdbcTemplate(app.getBean(DataSource.class));
            // Flyway's names are lower case in H2 too, so they are quoted; in H2 it also notes the table's creation
            assertThat(jdbc.queryForList(
                            "select \"version\" from \"flyway_schema_history\""
                                    + " where \"success\" and \"version\" is not null order by \"installed_rank\"",
                            String.class))
                    .containsExactly("0", "1", "1.1");

            // the old rows, read through Hibernate
            assertThat(app.getBean(MappingRuleRepository.class).findAll())
                    .extracting(MappingRule::getSourceDb, MappingRule::getTargetDb, MappingRule::getTargetDefinition)
                    .containsExactlyInAnyOrder(
                            tuple(DatabaseType.ORACLE, DatabaseType.POSTGRESQL, "numeric(19,4)"),
                            tuple(DatabaseType.SQLSERVER, null, "decimal(19,4)"));
            new TransactionTemplate(app.getBean(PlatformTransactionManager.class)).executeWithoutResult(tx -> {
                List<SyncRun> runs = app.getBean(SyncRunRepository.class).findAll();
                assertThat(runs).hasSize(1);
                SyncRun run = runs.get(0);
                assertThat(run.getSourceType()).isEqualTo(DatabaseType.ORACLE);
                assertThat(run.getTargetType()).isEqualTo(DatabaseType.POSTGRESQL);
                assertThat(run.getPhase()).isEqualTo(ApplyPhase.ALL);
                assertThat(run.getStrategy()).isEqualTo(ExistingTableStrategy.ALTER_ADD_COLUMNS);
                assertThat(run.getStatus()).isEqualTo(RunStatus.SUCCESS);
                assertThat(run.getStatements())
                        .extracting(SyncRunStatement::getTable)
                        .containsExactlyInAnyOrder("ORDERS", "CUSTOMERS");
            });
        }
    }
}
