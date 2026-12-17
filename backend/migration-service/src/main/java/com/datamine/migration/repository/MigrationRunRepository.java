package com.datamine.migration.repository;

import com.datamine.migration.domain.MigrationRun;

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

public interface MigrationRunRepository extends JpaRepository<MigrationRun, Long> {

    /** Newest first. */
    Page<MigrationRun> findByMigrationIdOrderByStartedAtDescIdDesc(Long migrationId, Pageable page);

    Optional<MigrationRun> findFirstByMigrationIdAndRunOrderByIdDesc(Long migrationId, Integer run);

    boolean existsByMigrationId(Long migrationId);

    @Query("select distinct r.migrationId from MigrationRun r where r.migrationId in :ids")
    List<Long> migrationsWithHistory(@Param("ids") Collection<Long> ids);

    @Modifying
    @Transactional
    @Query("delete from MigrationRun r where r.migrationId = :migrationId")
    int deleteByMigration(@Param("migrationId") Long migrationId);
}
