package com.datamine.auth;

import static com.datamine.common.security.Permission.AUDIT_READ;
import static com.datamine.common.security.Permission.DASHBOARD_VIEW;
import static com.datamine.common.security.Permission.MIGRATION_RUN;
import static com.datamine.common.security.Permission.QUERY_RUN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.auth.domain.Role;
import com.datamine.auth.domain.UserAccount;
import com.datamine.auth.repository.RoleRepository;
import com.datamine.auth.repository.UserRepository;
import com.datamine.auth.repository.UserSessionRepository;
import com.datamine.common.data.OldDatabase;
import com.datamine.common.security.Permission;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.EnumSet;

/**
 * Databases made by DataMine 1.0.1 and 1.1.0 (their tables as Hibernate made them, see OldDatabase) are brought up to
 * date when the service starts, and keep their rows.
 */
@ExtendWith(OutputCaptureExtension.class)
class UpgradeTest {

    @TempDir
    Path dataDir;

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    void anH2DatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.h2(dataDir, "auth", version)) {
            upgrades(db, version);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"1.0.1", "1.1.0"})
    @EnabledIfEnvironmentVariable(named = OldDatabase.PG_HOST, matches = ".+")
    void aPostgresqlDatabaseOf(String version) throws Exception {
        try (OldDatabase db = OldDatabase.postgresql("auth", version)) {
            upgrades(db, version);
        }
    }

    @Test
    void tablesThatDoNotMatchTheCodeStopTheService(CapturedOutput output) throws Exception {
        try (OldDatabase db = OldDatabase.h2(dataDir, "auth", "1.1.0")) {
            db.start(AuthServiceApplication.class).close();
            db.execute("alter table app_user drop column theme");

            assertThatThrownBy(() -> db.start(AuthServiceApplication.class)).hasStackTraceContaining("theme");
            assertThat(output)
                    .contains("The tables of auth-service do not match this version of DataMine:"
                            + " missing column [theme] in table [app_user].")
                    .contains("flyway_schema_history");
        }
    }

    private static void upgrades(OldDatabase db, String version) {
        try (ConfigurableApplicationContext app = db.start(AuthServiceApplication.class)) {
            JdbcTemplate jdbc = new JdbcTemplate(app.getBean(DataSource.class));
            // Flyway's names are lower case in H2 too, so they are quoted; in H2 it also notes the table's creation
            assertThat(jdbc.queryForList(
                            "select \"version\" from \"flyway_schema_history\""
                                    + " where \"success\" and \"version\" is not null order by \"installed_rank\"",
                            String.class))
                    .containsExactly("0", "1", "1.1", "2", "3");

            // the old rows, read through Hibernate
            UserRepository users = app.getBean(UserRepository.class);
            assertThat(users.findAll()).extracting(UserAccount::getUsername).containsExactlyInAnyOrder("ada", "ed");
            UserAccount ed = users.findByUsername("ed").orElseThrow();
            assertThat(ed.getEmail()).isEqualTo("ed@example.com");
            assertThat(ed.getTheme()).isEqualTo("light");
            assertThat(ed.getRoles()).extracting(Role::getName).containsExactlyInAnyOrder("DATA_ENGINEER", "AUDITOR");
            assertThat(jdbc.queryForObject(
                            "select details from audit_event where username = 'ed' and outcome = 'FAILURE'",
                            String.class))
                    .isEqualTo("Bad credentials");

            // 1.2's sessions: nobody is signed in yet, and every token version starts at 0
            assertThat(users.findAll()).extracting(UserAccount::getTokenVersion).containsOnly(0);
            assertThat(app.getBean(UserSessionRepository.class).count()).isZero();
            // 1.2's passwords: nobody must change theirs yet (signing in with the built-in one will ask), no history,
            // and no waits: the old lock is gone with its columns
            assertThat(users.findAll())
                    .extracting(UserAccount::isMustChangePassword)
                    .containsOnly(false);
            assertThat(jdbc.queryForObject("select count(*) from password_history", Integer.class))
                    .isZero();
            assertThat(jdbc.queryForObject("select count(*) from sign_in_failure", Integer.class))
                    .isZero();

            RoleRepository roles = app.getBean(RoleRepository.class);
            // ADMIN gets every permission at each start: values 1.0's enum columns refused included
            assertThat(roles.findByName("ADMIN").orElseThrow().getPermissions())
                    .containsExactlyInAnyOrder(Permission.values());
            Role engineer = roles.findByName("DATA_ENGINEER").orElseThrow();
            assertThat(engineer.getDefaultsVersion()).isEqualTo(2);
            if (version.equals("1.0.1")) {
                // a 1.0 install's data engineers get what 1.1 added to their defaults
                assertThat(engineer.getPermissions()).isEqualTo(EnumSet.of(DASHBOARD_VIEW, MIGRATION_RUN, QUERY_RUN));
                assertThat(roles.findByName("AUDITOR").orElseThrow().getPermissions())
                        .isEqualTo(EnumSet.of(AUDIT_READ));
            } else {
                // taken away by an administrator in 1.1: stays away
                assertThat(engineer.getPermissions()).isEqualTo(EnumSet.of(DASHBOARD_VIEW, MIGRATION_RUN));
                assertThat(roles.findByName("AUDITOR").orElseThrow().getPermissions())
                        .isEqualTo(EnumSet.of(AUDIT_READ, QUERY_RUN));
            }
        }
    }
}
