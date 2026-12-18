package com.datamine.connection.repository;

import com.datamine.connection.domain.SavedQuery;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface SavedQueryRepository extends JpaRepository<SavedQuery, Long> {

    /** The person's own queries and those others share, by name. */
    @Query("select q from SavedQuery q where q.owner = :owner or q.shared = true order by q.nameKey, q.owner")
    List<SavedQuery> visibleTo(@Param("owner") String owner);

    long countByOwner(String owner);

    boolean existsByOwnerAndNameKey(String owner, String nameKey);

    boolean existsByOwnerAndNameKeyAndIdNot(String owner, String nameKey, Long id);
}
