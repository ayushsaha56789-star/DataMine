package com.datamine.common.data;

import static org.assertj.core.api.Assertions.assertThat;

import org.hibernate.tool.schema.spi.SchemaManagementException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.mock.env.MockEnvironment;

class TablesMismatchFailureAnalyzerTest {

    private final TablesMismatchFailureAnalyzer analyzer = new TablesMismatchFailureAnalyzer(
            new MockEnvironment().withProperty("spring.application.name", "auth-service"));

    @Test
    void namesTheServiceTheTableAndTheColumn() {
        SchemaManagementException hibernate =
                new SchemaManagementException("Schema validation: missing column [theme] in table [app_user]");
        // as Spring reports it: the entity manager factory could not be built
        Throwable failure = new BeanCreationException(
                "entityManagerFactory",
                "Unable to build Hibernate SessionFactory",
                new IllegalStateException(hibernate));

        FailureAnalysis analysis = analyzer.analyze(failure);

        assertThat(analysis.getDescription())
                .isEqualTo("The tables of auth-service do not match this version of DataMine:"
                        + " missing column [theme] in table [app_user].");
        assertThat(analysis.getAction()).contains("db/migration", "flyway_schema_history", "by hand");
        assertThat(analysis.getCause()).isSameAs(hibernate);
    }

    @Test
    void readsHibernate6sWordingToo() {
        FailureAnalysis analysis =
                analyzer.analyze(new SchemaManagementException("Schema-validation: missing table [saved_query]"));

        assertThat(analysis.getDescription()).endsWith("DataMine: missing table [saved_query].");
    }

    @Test
    void leavesOtherFailuresToSpringBoot() {
        assertThat(analyzer.analyze(new IllegalStateException("Port 8081 was already in use")))
                .isNull();
        // the same exception type, but not from the check of the tables
        assertThat(analyzer.analyze(
                        new SchemaManagementException("Unable to execute schema management to JDBC target")))
                .isNull();
    }

    @Test
    void aCauseThatLoopsEnds() {
        IllegalStateException first = new IllegalStateException("first");
        IllegalStateException second = new IllegalStateException("second", first);
        first.initCause(second);

        assertThat(analyzer.analyze(first)).isNull();
    }

    @Test
    void withoutAServiceNameSaysThisService() {
        FailureAnalysis analysis = new TablesMismatchFailureAnalyzer(new MockEnvironment())
                .analyze(new SchemaManagementException("Schema validation: missing sequence [app_user_seq]"));

        assertThat(analysis.getDescription()).startsWith("The tables of this service do not match");
    }
}
