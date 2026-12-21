package com.datamine.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.datamine.common.crypto.SecretCipher;
import com.datamine.common.data.OldDatabase;
import com.datamine.dialect.DatabaseType;
import com.datamine.migration.domain.LoadMode;
import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationRun;
import com.datamine.migration.domain.MigrationStatus;
import com.datamine.migration.domain.RunOutcome;
import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.domain.Validation;
import com.datamine.migration.domain.Webhook;
import com.datamine.migration.repository.MigrationLogRepository;
import com.datamine.migration.repository.MigrationRepository;
import com.datamine.migration.repository.MigrationRunRepository;
import com.datamine.migration.repository.WebhookRepository;
import com.datamine.migration.service.WebhookSecrets;

import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;

/**
 * Databases made by DataMine 1.0.1 and 1.1.0 (their tables as Hibernate made them, Spring Batch's included, see
 * OldDatabase) are brought up to date when the service starts, and keep their rows.
 */
class UpgradeTest {

    @TempDir
    Path dataDir;

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    void anH2DatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.h2(dataDir, "migrations", version)) {
            upgrades(db, version);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    @EnabledIfEnvironmentVariable(named = OldDatabase.PG_HOST, matches = ".+")
    void aPostgresqlDatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.postgresql("migrations", version)) {
            upgrades(db, version);
        }
    }

    private static void upgrades(OldDatabase db, String version) {
        try (ConfigurableApplicationContext app = db.start(
                MigrationServiceApplication.class,
                "--datamine.audit.enabled=false",
                "--datamine.migration.schedule-poll=0",
                "--datamine.notify.webhook-poll=0")) {
            JdbcTemplate jdbc = new JdbcTemplate(app.getBean(DataSource.class));
            // Flyway's names are lower case in H2 too, so they are quoted; in H2 it also notes the table's creation
            assertThat(jdbc.queryForList(
                            "select \"version\" from \"flyway_schema_history\""
                                    + " where \"success\" and \"version\" is not null order by \"installed_rank\"",
                            String.class))
                    .containsExactly("0", "1", "1.1", "2");
            boolean from10 = version.equals("1.0.1");

            // the old rows, read through Hibernate
            new TransactionTemplate(app.getBean(PlatformTransactionManager.class)).executeWithoutResult(tx -> {
                List<Migration> all = app.getBean(MigrationRepository.class).findAll();
                assertThat(all).hasSize(1);
                Migration m = all.get(0);
                assertThat(m.getName()).isEqualTo("Sales to warehouse");
                assertThat(m.getStatus()).isEqualTo(MigrationStatus.COMPLETED_WITH_WARNINGS);
                assertThat(m.getSourceType()).isEqualTo(DatabaseType.ORACLE);
                assertThat(m.getRun()).isEqualTo(1);
                assertThat(m.getOptions().getLoadMode()).isEqualTo(LoadMode.TRUNCATE_INSERT);
                assertThat(m.getOptions().getFetchSize()).isEqualTo(500);
                // a column 1.1 added: false for migrations of 1.0
                assertThat(m.getOptions().isCompareAfterRun()).isEqualTo(!from10);
                assertThat(m.getTables())
                        .extracting(
                                TableTask::getSourceTable,
                                TableTask::getStatus,
                                TableTask::getValidation,
                                TableTask::getRowsWritten,
                                TableTask::getRowsUpdated,
                                TableTask::isWindowed)
                        .containsExactlyInAnyOrder(
                                tuple(
                                        "ORDERS",
                                        TableStatus.COMPLETED,
                                        Validation.MATCH,
                                        120L,
                                        from10 ? 0L : 7L,
                                        !from10),
                                tuple("CUSTOMERS", TableStatus.COMPLETED, Validation.MISMATCH, 44L, 0L, false));
            });
            assertThat(app.getBean(MigrationLogRepository.class).count()).isEqualTo(1);

            // 1.0's run gets its line in the history (once); 1.1's history stays as it was
            List<MigrationRun> runs = app.getBean(MigrationRunRepository.class).findAll();
            assertThat(runs)
                    .extracting(MigrationRun::getRun, MigrationRun::getOutcome, MigrationRun::getRowsWritten)
                    .containsExactly(tuple(1, RunOutcome.COMPLETED_WITH_WARNINGS, 164L));
            assertThat(runs.get(0).getStartedBy()).isEqualTo("ed");

            // Spring Batch's tables, as the old version made them, take a new job's bookkeeping
            JobRepository batch = app.getBean(JobRepository.class);
            JobParameters parameters =
                    new JobParametersBuilder().addString("check", "upgrade").toJobParameters();
            JobInstance instance = batch.createJobInstance("upgradeCheck", parameters);
            JobExecution execution = batch.createJobExecution(instance, parameters, new ExecutionContext());
            assertThat(batch.getJobInstance("upgradeCheck", parameters).getInstanceId())
                    .isEqualTo(instance.getInstanceId());
            assertThat(execution.getId()).isPositive();

            // 1.1's webhook, saved with 1.1's development key, was moved to this installation's key at start: its
            // address and secret read as they were, and nothing is left on an older key
            SecretCipher cipher = app.getBean(SecretCipher.class);
            List<Webhook> webhooks = app.getBean(WebhookRepository.class).findAll();
            if (from10) {
                assertThat(webhooks).isEmpty();
            } else {
                assertThat(webhooks).hasSize(1);
                Webhook w = webhooks.get(0);
                assertThat(w.getUrl()).startsWith("v2:" + cipher.keyId() + ":");
                assertThat(w.getSecret()).startsWith("v2:" + cipher.keyId() + ":");
                assertThat(cipher.decrypt(w.getUrl(), w.getUid() + ":url"))
                        .isEqualTo("https://hooks.example.com/datamine/fixture");
                assertThat(cipher.decrypt(w.getSecret(), w.getUid() + ":secret"))
                        .isEqualTo("fixture-signing-secret");
                assertThat(w.getUrlHint()).isEqualTo("hooks.example.com");
            }
            assertThat(app.getBean(WebhookSecrets.class).status())
                    .extracting(s -> s.current(), s -> s.older(), s -> s.unreadable())
                    .containsExactly(from10 ? 0L : 1L, 0L, 0L);
        }
    }
}
