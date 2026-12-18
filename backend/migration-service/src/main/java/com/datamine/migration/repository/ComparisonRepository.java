package com.datamine.migration.repository;

import com.datamine.migration.domain.CompareStatus;
import com.datamine.migration.domain.Comparison;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ComparisonRepository extends JpaRepository<Comparison, Long> {

    /** Newest first. */
    Page<Comparison> findByMigrationIdOrderByIdDesc(Long migrationId, Pageable page);

    Optional<Comparison> findFirstByMigrationIdOrderByIdDesc(Long migrationId);

    Optional<Comparison> findByIdAndMigrationId(Long id, Long migrationId);

    boolean existsByMigrationIdAndStatus(Long migrationId, CompareStatus status);

    List<Comparison> findByStatus(CompareStatus status);

    @Query("select c.id from Comparison c where c.migrationId = :migrationId order by c.id desc")
    List<Long> idsNewestFirst(@Param("migrationId") Long migrationId);

    /** Who asked a running compare to stop (a targeted update: the compare may be finishing at the same time). */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update Comparison c set c.stoppedBy = :by
             where c.id = :id and c.status = com.datamine.migration.domain.CompareStatus.RUNNING""")
    int stopRequested(@Param("id") Long id, @Param("by") String by);

    @Modifying
    @Transactional
    @Query("delete from Comparison c where c.id in :ids")
    int deleteByIds(@Param("ids") Collection<Long> ids);

    @Modifying
    @Transactional
    @Query("delete from Comparison c where c.migrationId = :migrationId")
    int deleteByMigration(@Param("migrationId") Long migrationId);
}
