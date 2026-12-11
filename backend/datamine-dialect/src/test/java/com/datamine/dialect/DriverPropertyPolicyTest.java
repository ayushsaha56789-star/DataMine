package com.datamine.dialect;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.jdbc.DriverPropertyPolicy;
import com.datamine.dialect.jdbc.JdbcUrls;

import org.junit.jupiter.api.Test;

import java.util.Map;

class DriverPropertyPolicyTest {

    private static ConnectionSpec spec(DatabaseType type, String url, Map<String, String> props) {
        return new ConnectionSpec(type, "db.local", null, "app", "u", "p", false, null, url, props);
    }

    @Test
    void ordinaryDriverPropertiesAreAllowed() {
        assertThat(DriverPropertyPolicy.propertyProblem("sslmode")).isNull();
        assertThat(DriverPropertyPolicy.propertyProblem("oracle.net.CONNECT_TIMEOUT"))
                .isNull();
        assertThat(DriverPropertyPolicy.propertyProblem("trustStore")).isNull();
        assertThat(DriverPropertyPolicy.problems(
                        spec(DatabaseType.POSTGRESQL, null, Map.of("ApplicationName", "x", "sslmode", "require"))))
                .isEmpty();
    }

    @Test
    void propertiesThatLoadCodeOrWriteFilesAreRefused() {
        for (String key : new String[] {
            "socketFactory",
            "sslfactory",
            "socketFactoryClass",
            "clientRerouteServerListJNDIName",
            "authenticationPluginClassName",
            "sslpasswordcallback",
            "sslhostnameverifier",
            "loggerFile",
            "traceDirectory",
            "oracle.jdbc.Trace"
        }) {
            assertThat(DriverPropertyPolicy.propertyProblem(key)).as(key).contains("is not allowed");
        }
        assertThat(DriverPropertyPolicy.propertyProblem("PASSWORD")).contains("own fields");
        assertThat(DriverPropertyPolicy.propertyProblem(" ")).isNotNull();
    }

    @Test
    void customUrlsMustMatchTheEngineAndCarryNoDeniedOptions() {
        assertThat(DriverPropertyPolicy.urlProblem(DatabaseType.POSTGRESQL, "jdbc:postgresql://factory-db:5432/app"))
                .as("a host name that only looks like a property is fine")
                .isNull();
        assertThat(DriverPropertyPolicy.urlProblem(
                        DatabaseType.POSTGRESQL, "jdbc:postgresql://h/app?sslmode=require&ApplicationName=x"))
                .isNull();
        assertThat(DriverPropertyPolicy.urlProblem(
                        DatabaseType.ORACLE,
                        "jdbc:oracle:thin:@(DESCRIPTION=(ADDRESS=(PROTOCOL=TCP)(HOST=h)(PORT=1521))"
                                + "(CONNECT_DATA=(SERVICE_NAME=svc)))"))
                .isNull();

        assertThat(DriverPropertyPolicy.urlProblem(DatabaseType.ORACLE, "jdbc:postgresql://h/app"))
                .contains("must start with jdbc:oracle:thin:");
        assertThat(DriverPropertyPolicy.urlProblem(DatabaseType.POSTGRESQL, "jdbc:h2:mem:x"))
                .contains("must start with jdbc:postgresql:");
        assertThat(DriverPropertyPolicy.urlProblem(
                        DatabaseType.POSTGRESQL, "jdbc:postgresql://h/app?socketFactory=x.Evil"))
                .contains("socketFactory");
        assertThat(DriverPropertyPolicy.urlProblem(
                        DatabaseType.DB2, "jdbc:db2://h:50000/SAMPLE:clientRerouteServerListJNDIName=ldap://x;"))
                .contains("not allowed");
        assertThat(DriverPropertyPolicy.urlProblem(
                        DatabaseType.SQLSERVER, "jdbc:sqlserver://h:1433;databaseName=app;password=secret"))
                .contains("own fields");
        assertThat(DriverPropertyPolicy.urlProblem(DatabaseType.ORACLE, "jdbc:oracle:thin:scott/tiger@//h:1521/svc"))
                .contains("own fields");
        assertThat(DriverPropertyPolicy.urlProblem(DatabaseType.ORACLE, "jdbc:oracle:thin:@//h:1521/svc"))
                .isNull();
    }

    @Test
    void hostAndDatabaseCannotSmuggleDriverOptionsIntoTheUrl() {
        assertThat(JdbcUrls.hostProblem(DatabaseType.POSTGRESQL, "db-01.corp.local"))
                .isNull();
        assertThat(JdbcUrls.hostProblem(DatabaseType.POSTGRESQL, "10.0.0.7")).isNull();
        assertThat(JdbcUrls.hostProblem(DatabaseType.POSTGRESQL, "[fe80::1%eth0]"))
                .isNull();
        assertThat(JdbcUrls.hostProblem(DatabaseType.SQLSERVER, "db01\\SQLEXPRESS"))
                .isNull();
        assertThat(JdbcUrls.hostProblem(DatabaseType.POSTGRESQL, "db01\\SQLEXPRESS"))
                .isNotNull();
        assertThat(JdbcUrls.hostProblem(DatabaseType.POSTGRESQL, "h/app?socketFactory=x"))
                .isNotNull();
        assertThat(JdbcUrls.hostProblem(DatabaseType.ORACLE, "jdbc://h")).isNotNull();
        assertThat(JdbcUrls.hostProblem(DatabaseType.ORACLE, " ")).isEqualTo("Host is required");

        assertThat(JdbcUrls.databaseProblem(DatabaseType.ORACLE, "ORCLPDB1.localdomain"))
                .isNull();
        assertThat(JdbcUrls.databaseProblem(DatabaseType.POSTGRESQL, "données_2026"))
                .isNull();
        assertThat(JdbcUrls.databaseProblem(DatabaseType.POSTGRESQL, "app?socketFactory=x.Evil"))
                .isNotNull();
        assertThat(JdbcUrls.databaseProblem(DatabaseType.SQLSERVER, "app;integratedSecurity=true"))
                .isNotNull();
        assertThat(JdbcUrls.databaseProblem(DatabaseType.ORACLE, null)).isEqualTo("Service name / SID is required");

        ConnectionSpec smuggled = new ConnectionSpec(
                DatabaseType.POSTGRESQL, "h", null, "app?socketFactory=x", "u", "p", false, null, null, Map.of());
        assertThatThrownBy(() -> ConnectionTester.open(smuggled, 2)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theEngineRefusesToConnectWithADeniedProperty() {
        ConnectionSpec bad = spec(DatabaseType.POSTGRESQL, null, Map.of("socketFactory", "x.Evil"));
        assertThatThrownBy(() -> ConnectionTester.open(bad, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("socketFactory");
        ConnectionTester.Outcome outcome = ConnectionTester.test(bad, 2);
        assertThat(outcome.success()).isFalse();
        assertThat(outcome.message()).contains("socketFactory");
    }
}
