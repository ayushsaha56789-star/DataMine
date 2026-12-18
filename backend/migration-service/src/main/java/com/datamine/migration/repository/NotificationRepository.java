package com.datamine.migration.repository;

import com.datamine.migration.domain.Notification;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

public interface NotificationRepository extends JpaRepository<Notification, Long> {

    /** Newest first. */
    Page<Notification> findByRecipientOrderByIdDesc(String recipient, Pageable page);

    Page<Notification> findByRecipientAndReadAtIsNullOrderByIdDesc(String recipient, Pageable page);

    long countByRecipientAndReadAtIsNull(String recipient);

    Optional<Notification> findFirstByRecipientOrderByIdDesc(String recipient);

    Optional<Notification> findByIdAndRecipient(Long id, String recipient);

    @Modifying
    @Transactional
    @Query("update Notification n set n.readAt = :at where n.recipient = :recipient and n.readAt is null")
    int readAll(@Param("recipient") String recipient, @Param("at") Instant at);

    @Modifying
    @Transactional
    @Query("delete from Notification n where n.createdAt < :before")
    int deleteOlderThan(@Param("before") Instant before);
}
