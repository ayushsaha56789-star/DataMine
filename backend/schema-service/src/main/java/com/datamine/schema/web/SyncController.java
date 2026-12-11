package com.datamine.schema.web;

import com.datamine.common.web.PageResponse;
import com.datamine.schema.dto.SchemaDtos.ApplyRequest;
import com.datamine.schema.dto.SchemaDtos.ApplyResult;
import com.datamine.schema.dto.SchemaDtos.SyncPlanDto;
import com.datamine.schema.dto.SchemaDtos.SyncRequest;
import com.datamine.schema.dto.SchemaDtos.SyncRunDto;
import com.datamine.schema.service.HistoryService;
import com.datamine.schema.service.SyncService;

import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Plan, apply and history. Planning and applying also need CONNECTION_USE on both connections. */
@RestController
@RequestMapping("/api/schema")
public class SyncController {

    private final SyncService sync;
    private final HistoryService history;

    public SyncController(SyncService sync, HistoryService history) {
        this.sync = sync;
        this.history = history;
    }

    @PostMapping("/plan")
    @PreAuthorize("hasAuthority('SCHEMA_READ') and hasAuthority('CONNECTION_USE')")
    public SyncPlanDto plan(@Valid @RequestBody SyncRequest request) {
        return sync.plan(request);
    }

    @PostMapping("/apply")
    @PreAuthorize("hasAuthority('SCHEMA_SYNC') and hasAuthority('CONNECTION_USE')")
    public ApplyResult apply(@Valid @RequestBody ApplyRequest request) {
        return sync.apply(request);
    }

    @GetMapping("/history")
    @PreAuthorize("hasAuthority('SCHEMA_READ')")
    public PageResponse<SyncRunDto> history(
            @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
        return history.list(page, size);
    }

    @GetMapping("/history/{id}")
    @PreAuthorize("hasAuthority('SCHEMA_READ')")
    public SyncRunDto run(@PathVariable Long id) {
        return history.get(id);
    }
}
