package com.datamine.migration.repository;

import com.datamine.migration.domain.MigrationSchedule;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ScheduleRepository extends JpaRepository<MigrationSchedule, Long> {

    Optional<MigrationSchedule> findByMigrationId(Long migrationId);

    List<MigrationSchedule> findByMigrationIdIn(Collection<Long> migrationIds);

    /** Switched on and due, the longest waiting first. */
    @Query("select s.id from MigrationSchedule s where s.enabled = true and s.nextRunAt <= :now order by s.nextRunAt")
    List<Long> due(@Param("now") Instant now);

    @Modifying
    @Transactional
    @Query("delete from MigrationSchedule s where s.migrationId = :migrationId")
    int deleteByMigration(@Param("migrationId") Long migrationId);
}
