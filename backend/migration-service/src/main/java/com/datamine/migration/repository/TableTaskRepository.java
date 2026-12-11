package com.datamine.migration.repository;

import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.domain.Validation;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/** Progress of each table, written by the batch job with targeted updates. */
public interface TableTaskRepository extends JpaRepository<TableTask, Long> {

    @Query("select t from TableTask t where t.migration.id = :migrationId order by t.position")
    List<TableTask> findByMigration(@Param("migrationId") Long migrationId);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update TableTask t set t.rowsTotal = :total, t.targetCountBefore = :before,
                   t.createdTable = case when :created = true then true else t.createdTable end
             where t.id = :id""")
    int prepared(
            @Param("id") Long id,
            @Param("total") long rowsTotal,
            @Param("before") long targetCountBefore,
            @Param("created") boolean createdTable);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update TableTask t set t.status = com.datamine.migration.domain.TableStatus.RUNNING, t.startedAt = :now,
                   t.endedAt = null, t.errorMessage = null, t.rowsAtStart = t.rowsWritten
             where t.id = :id""")
    int started(@Param("id") Long id, @Param("now") Instant now);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update TableTask t set t.rowsRead = :read, t.rowsWritten = :written, t.rowsSkipped = :skipped
             where t.id = :id""")
    int progress(
            @Param("id") Long id,
            @Param("read") long rowsRead,
            @Param("written") long rowsWritten,
            @Param("skipped") long rowsSkipped);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update TableTask t set t.status = :status, t.endedAt = :endedAt, t.errorMessage = :error where t.id = :id")
    int finished(
            @Param("id") Long id,
            @Param("status") TableStatus status,
            @Param("endedAt") Instant endedAt,
            @Param("error") String error);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("update TableTask t set t.validation = :validation, t.targetRowCount = :count where t.id = :id")
    int validated(
            @Param("id") Long id, @Param("validation") Validation validation, @Param("count") long targetRowCount);

    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update TableTask t set t.status = :status, t.endedAt = :endedAt, t.errorMessage = :error
             where t.migration.id = :migrationId and t.status = com.datamine.migration.domain.TableStatus.RUNNING""")
    int finishRunning(
            @Param("migrationId") Long migrationId,
            @Param("status") TableStatus status,
            @Param("endedAt") Instant endedAt,
            @Param("error") String error);
}
