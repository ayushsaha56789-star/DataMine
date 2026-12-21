package com.datamine.auth.repository;

import com.datamine.auth.domain.PasswordHistory;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface PasswordHistoryRepository extends JpaRepository<PasswordHistory, Long> {

    /** A user's passwords before the current one, the latest first. */
    List<PasswordHistory> findByUserIdOrderByChangedAtDescIdDesc(Long userId);
}
