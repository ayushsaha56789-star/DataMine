package com.datamine.common.data;

import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.diagnostics.FailureAnalyzer;
import org.springframework.core.env.Environment;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Explains a start that Hibernate's check of the tables stopped ({@code ddl-auto: validate}): the service's tables
 * do not match its code. Hibernate's message names the table and the column; this puts it first, with what to do,
 * instead of at the end of a long stack trace. Hibernate's exception is found by its class name, so this module
 * needs no Hibernate.
 */
public final class TablesMismatchFailureAnalyzer implements FailureAnalyzer {

    static final String VALIDATION_EXCEPTION = "org.hibernate.tool.schema.spi.SchemaManagementException";

    /** Hibernate 7 starts its message with "Schema validation: ", Hibernate 6 with "Schema-validation: ". */
    private static final Pattern VALIDATION_PREFIX = Pattern.compile("^Schema[ -]validation: ");

    private final Environment environment;

    public TablesMismatchFailureAnalyzer(Environment environment) {
        this.environment = environment;
    }

    @Override
    public FailureAnalysis analyze(Throwable failure) {
        Set<Throwable> seen = new HashSet<>();
        for (Throwable t = failure; t != null && seen.add(t); t = t.getCause()) {
            String message = t.getMessage();
            if (VALIDATION_EXCEPTION.equals(t.getClass().getName())
                    && message != null
                    && VALIDATION_PREFIX.matcher(message).find()) {
                return analysis(VALIDATION_PREFIX.matcher(message).replaceFirst(""), t);
            }
        }
        return null;
    }

    private FailureAnalysis analysis(String difference, Throwable cause) {
        String service = environment.getProperty("spring.application.name", "this service");
        return new FailureAnalysis(
                "The tables of " + service + " do not match this version of DataMine: " + difference + ".",
                "DataMine changes its tables only through the numbered scripts in db/migration, which run at each"
                        + " start and are listed in the table flyway_schema_history. The tables differ when they"
                        + " were changed by hand, when a newer version of DataMine has used this database, or when"
                        + " the code changed without a script. Undo the change by hand, go back to the newer version"
                        + " (or restore the backup taken before the upgrade), or add the missing script, for H2 and"
                        + " for PostgreSQL.",
                cause);
    }
}
