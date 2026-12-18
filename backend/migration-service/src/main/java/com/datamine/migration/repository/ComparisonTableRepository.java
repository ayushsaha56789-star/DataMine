package com.datamine.migration.repository;

import com.datamine.migration.domain.ComparisonTable;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface ComparisonTableRepository extends JpaRepository<ComparisonTable, Long> {

    List<ComparisonTable> findByComparisonIdOrderByPosition(Long comparisonId);

    List<ComparisonTable> findByComparisonIdInOrderByPosition(Collection<Long> comparisonIds);

    /** Progress while a table is compared. */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update ComparisonTable t set t.rowsRead = :read, t.matching = :matching, t.missing = :missing,
                   t.different = :different, t.skipped = :skipped
             where t.id = :id""")
    int progress(
            @Param("id") Long id,
            @Param("read") long rowsRead,
            @Param("matching") long matching,
            @Param("missing") long missing,
            @Param("different") long different,
            @Param("skipped") long skipped);

    @Modifying
    @Transactional
    @Query("delete from ComparisonTable t where t.comparisonId in :ids")
    int deleteByComparisons(@Param("ids") Collection<Long> comparisonIds);

    @Modifying
    @Transactional
    @Query("""
            delete from ComparisonTable t
             where t.comparisonId in (select c.id from Comparison c where c.migrationId = :migrationId)""")
    int deleteByMigration(@Param("migrationId") Long migrationId);
}
