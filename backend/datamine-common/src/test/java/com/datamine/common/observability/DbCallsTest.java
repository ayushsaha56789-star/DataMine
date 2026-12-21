package com.datamine.common.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Each call to a user's database as an observation: connecting, each statement, batches, errors, and the text. */
class DbCallsTest {

    private final List<Observation.Context> seen = new CopyOnWriteArrayList<>();

    private ObservationRegistry registry() {
        ObservationRegistry registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                seen.add(context);
            }
        });
        return registry;
    }

    private static String value(Observation.Context c, String key) {
        KeyValue v = c.getLowCardinalityKeyValue(key);
        if (v == null) v = c.getHighCardinalityKeyValue(key);
        return v == null ? null : v.getValue();
    }

    @Test
    void connectingAndEachStatementAreObservedWithTheirText() throws SQLException {
        ObservationRegistry registry = registry();
        try (Connection c = DbCalls.open(
                registry,
                "POSTGRESQL",
                "Sales",
                true,
                () -> DriverManager.getConnection("jdbc:h2:mem:dbcalls-a;DB_CLOSE_DELAY=-1"))) {
            try (Statement st = c.createStatement()) {
                st.execute("create table orders (id int primary key, note varchar(20))");
            }
            try (PreparedStatement ps = c.prepareStatement("insert into orders values (?, ?)")) {
                for (int i = 1; i <= 3; i++) {
                    ps.setInt(1, i);
                    ps.setString(2, "n" + i);
                    ps.addBatch();
                }
                assertThat(ps.executeBatch()).hasSize(3);
                assertThat(ps.getConnection()).isSameAs(c);
            }
            try (PreparedStatement ps = c.prepareStatement("/* count */ select count(*) from orders");
                    ResultSet rs = ps.executeQuery()) {
                rs.next();
                assertThat(rs.getInt(1)).isEqualTo(3);
            }
            assertThat(c.unwrap(Connection.class)).isNotSameAs(c);
        }

        assertThat(seen)
                .extracting(Observation.Context::getContextualName)
                .containsExactly(
                        "connect postgresql", "CREATE postgresql", "INSERT postgresql batch", "SELECT postgresql");
        assertThat(seen).allSatisfy(c -> {
            assertThat(c.getName()).isEqualTo(DbCalls.NAME);
            assertThat(value(c, "db.system")).isEqualTo("postgresql");
            assertThat(value(c, "datamine.connection")).isEqualTo("Sales");
            assertThat(c.getError()).isNull();
        });
        assertThat(value(seen.get(0), "db.operation")).isEqualTo("CONNECT");
        assertThat(value(seen.get(2), "db.operation.batch.size")).isEqualTo("3");
        assertThat(value(seen.get(2), "db.query.text")).isEqualTo("insert into orders values (?, ?)");
        assertThat(value(seen.get(3), "db.operation")).isEqualTo("SELECT");
    }

    @Test
    void aFailingCallCarriesItsErrorAndTheUsersSqlIsNotKept() throws SQLException {
        ObservationRegistry registry = registry();
        try (Connection c = DbCalls.open(
                registry,
                "ORACLE",
                "Workspace",
                false,
                () -> DriverManager.getConnection("jdbc:h2:mem:dbcalls-b;DB_CLOSE_DELAY=-1"))) {
            try (Statement st = c.createStatement()) {
                assertThatThrownBy(() -> st.executeQuery("select secret_value from missing_table where x = 'abc'"))
                        .isInstanceOf(SQLException.class);
            }
        }
        Observation.Context failed = seen.get(1);
        assertThat(failed.getContextualName()).isEqualTo("SELECT oracle");
        assertThat(failed.getError()).isInstanceOf(SQLException.class);
        assertThat(value(failed, "db.query.text")).isNull();

        // connecting that fails: the error, and the caller gets the driver's exception
        seen.clear();
        assertThatThrownBy(() -> DbCalls.open(registry, "DB2", "Down", true, () -> {
                    throw new SQLException("Connection refused");
                }))
                .isInstanceOf(SQLException.class)
                .hasMessage("Connection refused");
        assertThat(seen).singleElement().satisfies(c -> {
            assertThat(c.getContextualName()).isEqualTo("connect db2");
            assertThat(c.getError()).hasMessage("Connection refused");
        });
    }

    @Test
    void theOperationIsTheStatementsFirstWord() {
        assertThat(DbCalls.operation("SELECT 1")).isEqualTo("SELECT");
        assertThat(DbCalls.operation("  with x as (select 1) select * from x")).isEqualTo("SELECT");
        assertThat(DbCalls.operation("-- note\n(select 1)")).isEqualTo("SELECT");
        assertThat(DbCalls.operation("/* a */ insert into t values (1)")).isEqualTo("INSERT");
        assertThat(DbCalls.operation("MERGE INTO t")).isEqualTo("MERGE");
        assertThat(DbCalls.operation("truncate table t")).isEqualTo("TRUNCATE");
        assertThat(DbCalls.operation("exec sp_who")).isEqualTo("OTHER");
        assertThat(DbCalls.operation(null)).isEqualTo("OTHER");
        assertThat(DbCalls.operation("/* never closed")).isEqualTo("OTHER");
    }

    @Test
    void withoutObservationsTheConnectionIsTheDriversOwn() throws SQLException {
        try (Connection raw = DriverManager.getConnection("jdbc:h2:mem:dbcalls-c")) {
            assertThat(DbCalls.wrap(ObservationRegistry.NOOP, raw, "h2", "x", true))
                    .isSameAs(raw);
        }
    }
}
