package com.datamine.migration.service;

import com.datamine.dialect.sync.KeyStatement;
import com.datamine.dialect.transform.ColumnMappingSpec;
import com.datamine.dialect.transform.ComputedColumnSpec;
import com.datamine.migration.domain.CompareSample;

import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stores column settings, computed columns and data compare results as JSON, keeping only the fields that were
 * set.
 */
@Component
public class SpecJson {

    private static final TypeReference<List<ColumnMappingSpec>> COLUMNS = new TypeReference<>() {};
    private static final TypeReference<List<ComputedColumnSpec>> COMPUTED = new TypeReference<>() {};
    private static final TypeReference<List<KeyStatement>> KEYS = new TypeReference<>() {};
    private static final TypeReference<List<CompareSample>> SAMPLES = new TypeReference<>() {};
    private static final TypeReference<LinkedHashMap<String, Long>> COUNTS = new TypeReference<>() {};

    private final JsonMapper mapper = JsonMapper.builder()
            .changeDefaultPropertyInclusion(v -> v.withValueInclusion(JsonInclude.Include.NON_NULL))
            .build();

    public String write(Object value) {
        return value == null ? null : mapper.writeValueAsString(value);
    }

    public List<ColumnMappingSpec> columns(String json) {
        return json == null || json.isBlank() ? List.of() : mapper.readValue(json, COLUMNS);
    }

    public List<ComputedColumnSpec> computed(String json) {
        return json == null || json.isBlank() ? List.of() : mapper.readValue(json, COMPUTED);
    }

    public List<KeyStatement> keys(String json) {
        return json == null || json.isBlank() ? List.of() : mapper.readValue(json, KEYS);
    }

    /** The rows a data compare found wrong. */
    public List<CompareSample> samples(String json) {
        return json == null || json.isBlank() ? List.of() : mapper.readValue(json, SAMPLES);
    }

    /** Differences per column of a data compare, in the order they were stored. */
    public Map<String, Long> counts(String json) {
        return json == null || json.isBlank() ? Map.of() : mapper.readValue(json, COUNTS);
    }

    public JsonNode tree(String json) {
        return mapper.readTree(json == null || json.isBlank() ? "[]" : json);
    }
}
