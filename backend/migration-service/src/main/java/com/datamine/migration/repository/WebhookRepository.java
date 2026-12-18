package com.datamine.migration.repository;

import com.datamine.migration.domain.Webhook;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface WebhookRepository extends JpaRepository<Webhook, Long> {

    List<Webhook> findAllByOrderByNameAscIdAsc();

    List<Webhook> findByEnabledTrue();

    boolean existsByNameIgnoreCase(String name);

    boolean existsByNameIgnoreCaseAndIdNot(String name, Long id);
}
