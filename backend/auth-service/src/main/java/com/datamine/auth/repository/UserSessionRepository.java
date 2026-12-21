package com.datamine.auth.repository;

import com.datamine.auth.domain.UserSession;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public interface UserSessionRepository extends JpaRepository<UserSession, String> {

    List<UserSession> findByUserIdOrderByLastUsedAtDesc(Long userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from UserSession s where s.userId = :userId")
    int deleteByUser(@Param("userId") Long userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from UserSession s where s.userId = :userId and s.id <> :keep")
    int deleteByUserExcept(@Param("userId") Long userId, @Param("keep") String keep);

    /** Sessions past their maximum age, or not used since {@code idleSince}. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from UserSession s where s.expiresAt <= :now or s.lastUsedAt <= :idleSince")
    int deleteExpired(@Param("now") Instant now, @Param("idleSince") Instant idleSince);

    @Query("select s.userId, count(s) from UserSession s where s.userId in :userIds and s.expiresAt > :now"
            + " and s.lastUsedAt > :idleSince group by s.userId")
    List<Object[]> countActive(
            @Param("userIds") Collection<Long> userIds,
            @Param("now") Instant now,
            @Param("idleSince") Instant idleSince);

    /** Active sessions per user, for the users list. */
    default Map<Long, Long> activeCounts(Collection<Long> userIds, Instant now, Instant idleSince) {
        if (userIds.isEmpty()) return Map.of();
        return countActive(userIds, now, idleSince).stream()
                .collect(Collectors.toMap(r -> (Long) r[0], r -> (Long) r[1]));
    }
}
