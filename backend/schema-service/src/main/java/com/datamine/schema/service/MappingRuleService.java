package com.datamine.schema.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.security.CurrentUser;
import com.datamine.common.web.ApiException;
import com.datamine.dialect.types.TypeMappingRule;
import com.datamine.schema.domain.MappingRule;
import com.datamine.schema.dto.SchemaDtos.MappingRuleDto;
import com.datamine.schema.dto.SchemaDtos.MappingRuleRequest;
import com.datamine.schema.repository.MappingRuleRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Custom type-mapping rules. A rule's target definition is written into DDL that runs on the target database, so
 * only type syntax is accepted: letters, digits, spaces, {@code _ , ( )} and the placeholders {@code {length}},
 * {@code {precision}} and {@code {scale}}. No quotes, semicolons or comment markers can get in.
 */
@Service
public class MappingRuleService {

    private static final Pattern TYPE_NAME = Pattern.compile("[A-Z][A-Z0-9_ ]*");
    private static final Pattern DEFINITION = Pattern.compile("[A-Za-z][A-Za-z0-9_ ,(){}]*");
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{([^}]*)}");
    private static final Set<String> PLACEHOLDERS = Set.of("length", "precision", "scale");

    /** Most specific first (both engines named, then one, then "any to any"), then oldest first. */
    private static final Comparator<MappingRule> PRIORITY =
            Comparator.comparingInt(MappingRule::specificity).reversed().thenComparing(MappingRule::getId);

    private final MappingRuleRepository repository;
    private final AuditLogger audit;
    private final Clock clock;

    public MappingRuleService(MappingRuleRepository repository, AuditLogger audit, Clock clock) {
        this.repository = repository;
        this.audit = audit;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public List<MappingRuleDto> list() {
        return repository.findAll().stream()
                .sorted(PRIORITY)
                .map(MappingRuleService::toDto)
                .toList();
    }

    /** The rules in the order the type mapper tries them. */
    @Transactional(readOnly = true)
    public List<TypeMappingRule> activeRules() {
        return repository.findAll().stream()
                .sorted(PRIORITY)
                .map(MappingRule::toRule)
                .toList();
    }

    @Transactional
    public MappingRuleDto create(MappingRuleRequest request) {
        String typeName =
                request.sourceTypeName().trim().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        String definition = request.targetDefinition().trim().replaceAll("\\s+", " ");
        Map<String, String> errors = new LinkedHashMap<>();
        if (!TYPE_NAME.matcher(typeName).matches()) {
            errors.put(
                    "sourceTypeName",
                    "Use the type name only, e.g. NUMBER or VARCHAR2 (letters, digits, _ and spaces)");
        }
        String problem = definitionProblem(definition);
        if (problem != null) errors.put("targetDefinition", problem);
        if (!errors.isEmpty()) throw ApiException.invalid(errors);

        if (repository.existsByRuleKey(MappingRule.key(request.sourceDb(), typeName, request.targetDb()))) {
            throw ApiException.conflict("A rule for " + label(request.sourceDb()) + " " + typeName + " to "
                    + label(request.targetDb()) + " already exists; delete it first");
        }
        String description =
                request.description() == null || request.description().isBlank()
                        ? null
                        : request.description().trim();
        MappingRule rule = new MappingRule(
                request.sourceDb(),
                typeName,
                request.targetDb(),
                definition,
                description,
                CurrentUser.username(),
                clock.instant());
        repository.saveAndFlush(rule);
        audit.success("MAPPING_RULE_CREATE", describe(rule), null);
        return toDto(rule);
    }

    @Transactional
    public void delete(Long id) {
        MappingRule rule = repository.findById(id).orElseThrow(() -> ApiException.notFound("Mapping rule", id));
        repository.delete(rule);
        audit.success("MAPPING_RULE_DELETE", describe(rule), null);
    }

    static String definitionProblem(String definition) {
        if (!DEFINITION.matcher(definition).matches()) {
            return "Write a type such as NUMERIC({precision},{scale}): letters, digits, spaces, _ , ( ) and"
                    + " placeholders only";
        }
        Matcher m = PLACEHOLDER.matcher(definition);
        while (m.find()) {
            if (!PLACEHOLDERS.contains(m.group(1))) {
                return "Unknown placeholder {" + m.group(1) + "}: use {length}, {precision} or {scale}";
            }
        }
        String withoutPlaceholders = PLACEHOLDER.matcher(definition).replaceAll("");
        if (withoutPlaceholders.contains("{") || withoutPlaceholders.contains("}")) {
            return "Braces are only allowed around a placeholder";
        }
        int depth = 0;
        for (char ch : definition.toCharArray()) {
            if (ch == '(') depth++;
            if (ch == ')' && --depth < 0) break;
        }
        return depth == 0 ? null : "The parentheses do not match";
    }

    private static String describe(MappingRule rule) {
        return label(rule.getSourceDb()) + " " + rule.getSourceTypeName() + " → " + label(rule.getTargetDb()) + " "
                + rule.getTargetDefinition();
    }

    private static String label(Object db) {
        return db == null ? "any engine" : db.toString();
    }

    private static MappingRuleDto toDto(MappingRule r) {
        return new MappingRuleDto(
                r.getId(),
                r.getSourceDb(),
                r.getSourceTypeName(),
                r.getTargetDb(),
                r.getTargetDefinition(),
                r.getDescription(),
                r.getCreatedBy(),
                r.getCreatedAt());
    }
}
