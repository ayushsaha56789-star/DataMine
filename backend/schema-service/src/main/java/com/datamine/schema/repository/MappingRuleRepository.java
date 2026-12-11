package com.datamine.schema.repository;

import com.datamine.schema.domain.MappingRule;

import org.springframework.data.jpa.repository.JpaRepository;

public interface MappingRuleRepository extends JpaRepository<MappingRule, Long> {

    boolean existsByRuleKey(String ruleKey);
}
