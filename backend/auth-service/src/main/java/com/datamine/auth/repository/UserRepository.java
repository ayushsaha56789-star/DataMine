package com.datamine.auth.repository;

import com.datamine.auth.domain.UserAccount;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface UserRepository extends JpaRepository<UserAccount, Long> {

    Optional<UserAccount> findByUsername(String username);

    boolean existsByUsername(String username);

    long countByEnabledTrue();

    long countByRolesId(Long roleId);

    @Query("select count(distinct u) from UserAccount u join u.roles r where r.name = :role and u.enabled = true")
    long countEnabledWithRole(@Param("role") String role);

    /** {@code term} must already be lower case and wrapped in {@code %}. */
    @Query("select u from UserAccount u where lower(u.username) like :term or lower(u.fullName) like :term"
            + " or lower(u.email) like :term")
    Page<UserAccount> search(@Param("term") String term, Pageable pageable);
}
