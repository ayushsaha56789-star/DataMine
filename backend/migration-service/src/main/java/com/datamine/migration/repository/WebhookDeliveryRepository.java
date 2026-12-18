package com.datamine.migration.repository;

import com.datamine.migration.domain.DeliveryStatus;
import com.datamine.migration.domain.WebhookDelivery;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface WebhookDeliveryRepository extends JpaRepository<WebhookDelivery, Long> {

    /** Deliveries whose next attempt is due, oldest first. */
    @Query("select d.id from WebhookDelivery d where d.status in :open and d.nextAttemptAt <= :now"
            + " order by d.nextAttemptAt, d.id")
    List<Long> due(@Param("open") Collection<DeliveryStatus> open, @Param("now") Instant now, Pageable page);

    /** Newest first. */
    Page<WebhookDelivery> findByWebhookIdOrderByIdDesc(Long webhookId, Pageable page);

    Page<WebhookDelivery> findByWebhookIdAndStatusOrderByIdDesc(Long webhookId, DeliveryStatus status, Pageable page);

    Optional<WebhookDelivery> findByIdAndWebhookId(Long id, Long webhookId);

    long countByWebhookIdAndStatus(Long webhookId, DeliveryStatus status);

    @Modifying
    @Transactional
    @Query("delete from WebhookDelivery d where d.webhookId = :webhookId")
    int deleteByWebhook(@Param("webhookId") Long webhookId);

    /** Finished deliveries older than the cut-off. */
    @Modifying
    @Transactional
    @Query("delete from WebhookDelivery d where d.createdAt < :before and d.status in :finished")
    int deleteOlderThan(@Param("before") Instant before, @Param("finished") Collection<DeliveryStatus> finished);
}
