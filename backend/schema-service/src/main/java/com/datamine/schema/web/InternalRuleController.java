package com.datamine.schema.web;

import com.datamine.dialect.types.TypeMappingRule;
import com.datamine.schema.service.MappingRuleService;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Custom mapping rules for the migration service, so tables it creates follow the same rules as schema sync.
 * Guarded by the internal key only (the gateway never routes {@code /internal/**}); rules are settings, not secrets.
 */
@RestController
public class InternalRuleController {

    private final MappingRuleService rules;

    public InternalRuleController(MappingRuleService rules) {
        this.rules = rules;
    }

    /** In the order the type mapper tries them (most specific first). */
    @GetMapping("/internal/mapping-rules")
    public List<TypeMappingRule> rules() {
        return rules.activeRules();
    }
}
