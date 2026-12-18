package com.datamine.migration.web;

import com.datamine.common.web.PageResponse;
import com.datamine.migration.dto.CompareDtos.ComparisonDetail;
import com.datamine.migration.dto.CompareDtos.ComparisonSummary;
import com.datamine.migration.service.CompareService;

import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Data compares of a migration: its source rows (after the column settings) checked against the target rows with
 * the same key. Reading needs MIGRATION_READ (sample keys and values also CONNECTION_USE); starting needs
 * MIGRATION_RUN and CONNECTION_USE, as it opens both connections; stopping needs MIGRATION_RUN.
 */
@RestController
@RequestMapping("/api/migrations/{id}")
public class CompareController {

    private final CompareService compares;

    public CompareController(CompareService compares) {
        this.compares = compares;
    }

    /** Starts a compare in the background; follow it with the comparison it returns. */
    @PostMapping("/compare")
    @PreAuthorize("hasAuthority('MIGRATION_RUN') and hasAuthority('CONNECTION_USE')")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public ComparisonDetail start(@PathVariable Long id) {
        return compares.start(id);
    }

    /** The migration's compares, newest first (the last 20 are kept). */
    @GetMapping("/comparisons")
    @PreAuthorize("hasAuthority('MIGRATION_READ')")
    public PageResponse<ComparisonSummary> list(
            @PathVariable Long id,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return compares.list(id, page, size);
    }

    @GetMapping("/comparisons/{comparisonId}")
    @PreAuthorize("hasAuthority('MIGRATION_READ')")
    public ComparisonDetail get(@PathVariable Long id, @PathVariable Long comparisonId) {
        return compares.get(id, comparisonId);
    }

    @PostMapping("/comparisons/{comparisonId}/stop")
    @PreAuthorize("hasAuthority('MIGRATION_RUN')")
    public ComparisonDetail stop(@PathVariable Long id, @PathVariable Long comparisonId) {
        return compares.stop(id, comparisonId);
    }
}
