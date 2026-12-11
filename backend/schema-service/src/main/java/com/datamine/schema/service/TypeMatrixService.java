package com.datamine.schema.service;

import com.datamine.common.web.ApiException;
import com.datamine.dialect.DatabaseType;
import com.datamine.dialect.Dialect;
import com.datamine.dialect.Dialects;
import com.datamine.dialect.types.MappedType;
import com.datamine.dialect.types.TypeMapper;
import com.datamine.schema.dto.SchemaDtos.DialectInfo;
import com.datamine.schema.dto.SchemaDtos.TypeMappingRow;

import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The engines and how their types map to each other, including the custom rules. */
@Service
public class TypeMatrixService {

    private final MappingRuleService rules;

    public TypeMatrixService(MappingRuleService rules) {
        this.rules = rules;
    }

    public List<DialectInfo> dialects() {
        return Arrays.stream(DatabaseType.values())
                .map(t -> {
                    Dialect d = Dialects.of(t);
                    return new DialectInfo(t, t.label(), d.maxIdentifierLength(), d.identifierCase());
                })
                .toList();
    }

    /** Representative native types of {@code source} and what each becomes on {@code target}. */
    public List<TypeMappingRow> typeMappings(String source, String target) {
        Map<String, String> errors = new LinkedHashMap<>();
        DatabaseType from = parse(source, "source", errors);
        DatabaseType to = parse(target, "target", errors);
        if (!errors.isEmpty()) throw ApiException.invalid(errors);
        Dialect sourceDialect = Dialects.of(from);
        TypeMapper mapper = new TypeMapper(sourceDialect, Dialects.of(to), rules.activeRules());
        return sourceDialect.sampleTypes().stream()
                .map(sample -> {
                    MappedType m = mapper.map(sample.column());
                    return new TypeMappingRow(
                            sample.label(),
                            m.canonical().display(),
                            m.definition(),
                            m.lossy(),
                            m.note(),
                            m.ruleApplied());
                })
                .toList();
    }

    private static DatabaseType parse(String value, String field, Map<String, String> errors) {
        try {
            return DatabaseType.parse(value);
        } catch (IllegalArgumentException e) {
            errors.put(field, e.getMessage());
            return null;
        }
    }
}
