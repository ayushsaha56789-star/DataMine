package com.datamine.migration.repository;

import com.datamine.migration.domain.Migration;
import com.datamine.migration.domain.MigrationStatus;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Status changes made by the batch job are targeted updates, so they never overwrite what a request changed at
 * the same time (and the other way round).
 */
public interface MigrationRepository extends JpaRepository<Migration, Long>, JpaSpecificationExecutor<Migration> {

    List<Migration> findByStatusIn(Collection<MigrationStatus> statuses);

    @Query("select m.status from Migration m where m.id = :id")
    Optional<MigrationStatus> statusOf(@Param("id") Long id);

    @Query("select m.name from Migration m where m.id = :id")
    Optional<String> nameOf(@Param("id") Long id);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update Migration m set m.jobExecutionId = :execution where m.id = :id")
    int setJobExecution(@Param("id") Long id, @Param("execution") Long executionId);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update Migration m set m.status = com.datamine.migration.domain.MigrationStatus.RUNNING,
                   m.jobExecutionId = :execution, m.startedAt = coalesce(m.startedAt, :now)
             where m.id = :id and m.status = com.datamine.migration.domain.MigrationStatus.QUEUED""")
    int markRunning(@Param("id") Long id, @Param("execution") Long executionId, @Param("now") Instant now);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update Migration m set m.status = :to where m.id = :id and m.status in :from")
    int transition(
            @Param("id") Long id, @Param("from") Collection<MigrationStatus> from, @Param("to") MigrationStatus to);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update Migration m set m.status = :status, m.endedAt = :endedAt, m.errorMessage = :error
             where m.id = :id""")
    int finish(
            @Param("id") Long id,
            @Param("status") MigrationStatus status,
            @Param("endedAt") Instant endedAt,
            @Param("error") String error);

    /** In its own transaction: the keys must be on record before they are removed from the target. */
    @Modifying(clearAutomatically = true)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    @Query("update Migration m set m.pendingKeysJson = :json where m.id = :id")
    int setPendingKeys(@Param("id") Long id, @Param("json") String json);

    /** How many migrations are in each status (for the metrics). */
    @Query("select m.status, count(m) from Migration m group by m.status")
    List<Object[]> countByStatus();

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update Migration m set m.warnings = m.warnings + :count where m.id = :id")
    int addWarnings(@Param("id") Long id, @Param("count") int count);
}
