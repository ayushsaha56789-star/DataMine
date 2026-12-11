package com.datamine.schema.web;

import com.datamine.schema.dto.SchemaDtos.DialectInfo;
import com.datamine.schema.dto.SchemaDtos.MappingRuleDto;
import com.datamine.schema.dto.SchemaDtos.MappingRuleRequest;
import com.datamine.schema.dto.SchemaDtos.TypeMappingRow;
import com.datamine.schema.service.MappingRuleService;
import com.datamine.schema.service.TypeMatrixService;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Engines, the type-mapping matrix and custom mapping rules. */
@RestController
@RequestMapping("/api/schema")
public class SchemaController {

    private static final String CAN_READ = "hasAuthority('SCHEMA_READ')";
    private static final String CAN_SYNC = "hasAuthority('SCHEMA_SYNC')";

    private final TypeMatrixService matrix;
    private final MappingRuleService rules;

    public SchemaController(TypeMatrixService matrix, MappingRuleService rules) {
        this.matrix = matrix;
        this.rules = rules;
    }

    /** Any signed-in user. */
    @GetMapping("/dialects")
    public List<DialectInfo> dialects() {
        return matrix.dialects();
    }

    @GetMapping("/type-mappings")
    @PreAuthorize(CAN_READ)
    public List<TypeMappingRow> typeMappings(
            @RequestParam(required = false) String source, @RequestParam(required = false) String target) {
        return matrix.typeMappings(source, target);
    }

    @GetMapping("/mapping-rules")
    @PreAuthorize(CAN_READ)
    public List<MappingRuleDto> listRules() {
        return rules.list();
    }

    @PostMapping("/mapping-rules")
    @PreAuthorize(CAN_SYNC)
    @ResponseStatus(HttpStatus.CREATED)
    public MappingRuleDto createRule(@Valid @RequestBody MappingRuleRequest request) {
        return rules.create(request);
    }

    @DeleteMapping("/mapping-rules/{id}")
    @PreAuthorize(CAN_SYNC)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRule(@PathVariable Long id) {
        rules.delete(id);
    }
}
