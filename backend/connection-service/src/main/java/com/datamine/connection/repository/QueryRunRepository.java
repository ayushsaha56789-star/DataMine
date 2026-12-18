package com.datamine.connection.repository;

import com.datamine.connection.domain.QueryRun;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface QueryRunRepository extends JpaRepository<QueryRun, Long> {

    /** Newest first. */
    List<QueryRun> findByUsernameOrderByIdDesc(String username, Pageable page);

    @Query("select r.id from QueryRun r where r.username = :username order by r.id desc")
    List<Long> newestIds(@Param("username") String username, Pageable page);

    @Modifying
    @Transactional
    @Query("delete from QueryRun r where r.username = :username and r.id <= :id")
    int deleteUpTo(@Param("username") String username, @Param("id") Long id);

    @Modifying
    @Transactional
    @Query("delete from QueryRun r where r.username = :username")
    int deleteByUser(@Param("username") String username);
}
