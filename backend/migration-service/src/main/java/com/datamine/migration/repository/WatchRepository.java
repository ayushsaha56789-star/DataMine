package com.datamine.migration.repository;

import com.datamine.migration.domain.MigrationWatch;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface WatchRepository extends JpaRepository<MigrationWatch, Long> {

    boolean existsByMigrationIdAndUsername(Long migrationId, String username);

    long countByMigrationId(Long migrationId);

    @Query("select w.username from MigrationWatch w where w.migrationId = :migrationId order by w.username")
    List<String> usernames(@Param("migrationId") Long migrationId);

    @Modifying
    @Transactional
    @Query("delete from MigrationWatch w where w.migrationId = :migrationId and w.username = :username")
    int unwatch(@Param("migrationId") Long migrationId, @Param("username") String username);

    @Modifying
    @Transactional
    @Query("delete from MigrationWatch w where w.migrationId = :migrationId")
    int deleteByMigration(@Param("migrationId") Long migrationId);
}
