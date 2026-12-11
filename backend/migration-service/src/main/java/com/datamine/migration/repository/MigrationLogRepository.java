package com.datamine.migration.repository;

import com.datamine.migration.domain.MigrationLog;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface MigrationLogRepository extends JpaRepository<MigrationLog, Long> {

    List<MigrationLog> findTop500ByMigrationIdAndIdGreaterThanOrderByIdAsc(Long migrationId, Long afterId);

    @Modifying
    @Transactional
    @Query("delete from MigrationLog l where l.migrationId = :migrationId")
    int deleteByMigration(@Param("migrationId") Long migrationId);
}
