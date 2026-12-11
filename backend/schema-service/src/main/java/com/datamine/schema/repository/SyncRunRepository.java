package com.datamine.schema.repository;

import com.datamine.schema.domain.SyncRun;

import org.springframework.data.jpa.repository.JpaRepository;

public interface SyncRunRepository extends JpaRepository<SyncRun, Long> {}
