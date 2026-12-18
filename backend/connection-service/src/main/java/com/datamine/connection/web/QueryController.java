package com.datamine.connection.web;

import com.datamine.connection.dto.QueryDtos.HistoryEntry;
import com.datamine.connection.dto.QueryDtos.QueryRequest;
import com.datamine.connection.dto.QueryDtos.QueryResult;
import com.datamine.connection.dto.QueryDtos.SavedQueryRequest;
import com.datamine.connection.dto.QueryDtos.SavedQueryView;
import com.datamine.connection.service.QueryService;
import com.datamine.connection.service.SavedQueryService;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The SQL workspace (QUERY_RUN): read-only queries on a connection (also CONNECTION_USE), the caller's history
 * and saved queries.
 */
@RestController
@RequestMapping("/api")
@PreAuthorize("hasAuthority('QUERY_RUN')")
public class QueryController {

    private final QueryService queries;
    private final SavedQueryService saved;

    public QueryController(QueryService queries, SavedQueryService saved) {
        this.queries = queries;
        this.saved = saved;
    }

    @PostMapping("/connections/{id}/query")
    @PreAuthorize("hasAuthority('QUERY_RUN') and hasAuthority('CONNECTION_USE')")
    public QueryResult run(@PathVariable String id, @Valid @RequestBody QueryRequest request) {
        return queries.run(id, request);
    }

    @PostMapping("/queries/running/{runId}/stop")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void stop(@PathVariable String runId) {
        queries.stop(runId);
    }

    @GetMapping("/queries/history")
    public List<HistoryEntry> history(@RequestParam(defaultValue = "100") int limit) {
        return queries.history(limit);
    }

    @DeleteMapping("/queries/history")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearHistory() {
        queries.clearHistory();
    }

    @GetMapping("/queries/saved")
    public List<SavedQueryView> saved() {
        return saved.list();
    }

    @PostMapping("/queries/saved")
    @ResponseStatus(HttpStatus.CREATED)
    public SavedQueryView save(@Valid @RequestBody SavedQueryRequest request) {
        return saved.create(request);
    }

    @PutMapping("/queries/saved/{id}")
    public SavedQueryView update(@PathVariable Long id, @Valid @RequestBody SavedQueryRequest request) {
        return saved.update(id, request);
    }

    @DeleteMapping("/queries/saved/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        saved.delete(id);
    }
}
