package com.datamine.connection.repository;

import com.datamine.connection.domain.ConnectionProfile;
import com.datamine.connection.domain.TestStatus;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

public interface ConnectionRepository extends JpaRepository<ConnectionProfile, String> {

    boolean existsByNameKey(String nameKey);

    boolean existsByNameKeyAndIdNot(String nameKey, String id);

    /**
     * Stores a test outcome without touching the editable fields or the version, so a test that finishes while
     * someone edits the profile never overwrites the edit.
     */
    @Modifying(clearAutomatically = true)
    @Transactional
    @Query("""
            update ConnectionProfile c
               set c.lastTestStatus = :status, c.lastTestMessage = :message, c.lastTestedAt = :testedAt,
                   c.serverVersion = coalesce(:serverVersion, c.serverVersion)
             where c.id = :id""")
    int recordTest(
            @Param("id") String id,
            @Param("status") TestStatus status,
            @Param("message") String message,
            @Param("testedAt") Instant testedAt,
            @Param("serverVersion") String serverVersion);
}
