package com.datamine.migration.batch;

import com.datamine.common.client.ConnectionCredentials;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.ddl.NameMapper;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.dialect.types.TypeMappingRule;
import com.datamine.migration.domain.MigrationOptions;
import com.datamine.migration.domain.RunTrigger;
import com.datamine.migration.service.Credentials;

import java.util.List;

/**
 * Everything one launch of a migration job needs. The credentials were fetched for the user who pressed
 * start or restart and live only in memory, for as long as the job runs.
 *
 * @param trigger        a person, or the migration's schedule (then {@code startedBy} is the schedule's owner)
 * @param rulesAvailable false when schema-service could not be asked for the custom type rules
 */
public record RunContext(
        long migrationId,
        String name,
        int run,
        int attempt,
        String startedBy,
        RunTrigger trigger,
        ConnectionCredentials source,
        ConnectionCredentials target,
        String sourceSchema,
        String targetSchema,
        MigrationOptions options,
        List<TypeMappingRule> rules,
        boolean rulesAvailable,
        List<TaskSnapshot> tables) {

    public Dialect sourceDialect() {
        return Dialects.of(Credentials.type(source));
    }

    public Dialect targetDialect() {
        return Dialects.of(Credentials.type(target));
    }

    public TypeMapper types() {
        return new TypeMapper(sourceDialect(), targetDialect(), rules);
    }

    /** A fresh mapper: table and column names are pure functions; object names are unique per mapper. */
    public NameMapper names() {
        return new NameMapper(targetDialect(), options.getNameCase());
    }
}
