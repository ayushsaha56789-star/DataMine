package com.datamine.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.datamine.common.crypto.SecretCipher;
import com.datamine.common.data.OldDatabase;
import com.datamine.connection.domain.ConnectionProfile;
import com.datamine.connection.domain.Environment;
import com.datamine.connection.domain.QueryOutcome;
import com.datamine.connection.domain.QueryRun;
import com.datamine.connection.domain.SavedQuery;
import com.datamine.connection.domain.TestStatus;
import com.datamine.connection.repository.ConnectionRepository;
import com.datamine.connection.repository.QueryRunRepository;
import com.datamine.connection.repository.SavedQueryRepository;
import com.datamine.connection.service.ConnectionSecrets;
import com.datamine.connection.service.CredentialService;
import com.datamine.connection.service.ResolvedConnection;
import com.datamine.dialect.DatabaseType;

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
import java.util.Map;

/**
 * Databases made by DataMine 1.0.1 and 1.1.0 (their tables as Hibernate made them, see OldDatabase) are brought up to
 * date when the service starts, and keep their rows.
 */
class UpgradeTest {

    private static final String SALES = "3f2b8c1e-5d4a-4c7b-9e1f-0a6b2c3d4e5f";

    @TempDir
    Path dataDir;

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    void anH2DatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.h2(dataDir, "connections", version)) {
            upgrades(db, version);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    @EnabledIfEnvironmentVariable(named = OldDatabase.PG_HOST, matches = ".+")
    void aPostgresqlDatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.postgresql("connections", version)) {
            upgrades(db, version);
        }
    }

    private static void upgrades(OldDatabase db, String version) {
        try (ConfigurableApplicationContext app = db.start(ConnectionServiceApplication.class)) {
            JdbcTemplate jdbc = new JdbcTemplate(app.getBean(DataSource.class));
            // Flyway's names are lower case in H2 too, so they are quoted; in H2 it also notes the table's creation
            assertThat(jdbc.queryForList(
                            "select \"version\" from \"flyway_schema_history\""
                                    + " where \"success\" and \"version\" is not null order by \"installed_rank\"",
                            String.class))
                    .containsExactly("0", "1", "1.1");

            // the old rows, read through Hibernate. The password and the sslpassword property were saved with 1.1's
            // development key; at start they were moved to this installation's key (one more version of the row).
            String moved = "v2:" + app.getBean(SecretCipher.class).keyId() + ":";
            new TransactionTemplate(app.getBean(PlatformTransactionManager.class)).executeWithoutResult(tx -> {
                List<ConnectionProfile> all =
                        app.getBean(ConnectionRepository.class).findAll();
                assertThat(all).hasSize(1);
                ConnectionProfile sales = all.get(0);
                assertThat(sales.getId()).isEqualTo(SALES);
                assertThat(sales.getName()).isEqualTo("Sales");
                assertThat(sales.getType()).isEqualTo(DatabaseType.POSTGRESQL);
                assertThat(sales.getEnvironment()).isEqualTo(Environment.PROD);
                assertThat(sales.getLastTestStatus()).isEqualTo(TestStatus.SUCCESS);
                assertThat(sales.getPasswordSecret()).startsWith(moved);
                assertThat(sales.getVersion()).isEqualTo(4);
                assertThat(sales.getTags()).containsExactlyInAnyOrder("sales", "reporting");
                assertThat(sales.getProperties()).containsOnlyKeys("connectTimeout", "sslpassword");
                assertThat(sales.getProperties().get("connectTimeout")).isEqualTo("10");
                assertThat(sales.getProperties().get("sslpassword")).startsWith(moved);
            });
            ResolvedConnection resolved = app.getBean(CredentialService.class).resolve(SALES);
            assertThat(resolved.spec().password()).isEqualTo("fixture-password-of-sales");
            assertThat(resolved.spec().properties())
                    .isEqualTo(Map.of("connectTimeout", "10", "sslpassword", "fixture-ssl-passphrase"));
            assertThat(app.getBean(ConnectionSecrets.class).status())
                    .extracting(s -> s.current(), s -> s.older(), s -> s.unreadable())
                    .containsExactly(1L, 0L, 0L);

            List<SavedQuery> saved = app.getBean(SavedQueryRepository.class).findAll();
            List<QueryRun> runs = app.getBean(QueryRunRepository.class).findAll();
            if (version.equals("1.0.1")) {
                // the SQL workspace came with 1.1: its tables are there, empty
                assertThat(saved).isEmpty();
                assertThat(runs).isEmpty();
            } else {
                assertThat(saved)
                        .extracting(SavedQuery::getName, SavedQuery::isShared)
                        .containsExactly(tuple("Orders by region", true));
                assertThat(runs)
                        .extracting(QueryRun::getOutcome, QueryRun::getRowCount)
                        .containsExactly(tuple(QueryOutcome.SUCCESS, 4));
            }
        }
    }
}
