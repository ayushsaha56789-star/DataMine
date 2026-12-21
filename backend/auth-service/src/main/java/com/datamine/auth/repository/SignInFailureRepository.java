package com.datamine.auth.repository;

import com.datamine.auth.domain.SignInFailure;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface SignInFailureRepository extends JpaRepository<SignInFailure, SignInFailure.Key> {

    /** The row of one name and address, locked until the transaction ends: attempts at once count one by one. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select f from SignInFailure f where f.username = :username and f.address = :address")
    Optional<SignInFailure> findForUpdate(@Param("username") String username, @Param("address") String address);

    @Modifying
    @Query("delete from SignInFailure f where f.username = :username and f.address = :address")
    int deleteOne(@Param("username") String username, @Param("address") String address);

    @Modifying
    @Query("delete from SignInFailure f where f.username = :username")
    int deleteByUsername(@Param("username") String username);

    /** Failures nobody repeated for a while are forgotten. */
    @Modifying
    @Query("delete from SignInFailure f where f.lastFailureAt < :before")
    int deleteLastFailedBefore(@Param("before") Instant before);

    /** Per user name, the addresses with at least {@code from} wrong passwords in a row: {@code [username, count]}. */
    @Query("select f.username, count(f) from SignInFailure f where f.username in :usernames and f.failures >= :from"
            + " group by f.username")
    List<Object[]> slowedCounts(@Param("usernames") Collection<String> usernames, @Param("from") int from);
}
