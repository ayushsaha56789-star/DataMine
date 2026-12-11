package com.datamine.schema.service;

import com.datamine.common.web.ApiException;
import com.datamine.common.web.PageResponse;
import com.datamine.schema.domain.SyncRun;
import com.datamine.schema.dto.SchemaDtos.StatementResult;
import com.datamine.schema.dto.SchemaDtos.SyncRunDto;
import com.datamine.schema.repository.SyncRunRepository;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/** Past applies, newest first. */
@Service
public class HistoryService {

    private final SyncRunRepository runs;

    public HistoryService(SyncRunRepository runs) {
        this.runs = runs;
    }

    @Transactional(readOnly = true)
    public PageResponse<SyncRunDto> list(Integer page, Integer size) {
        Sort newestFirst = Sort.by(Sort.Order.desc("startedAt"), Sort.Order.desc("id"));
        return PageResponse.of(runs.findAll(PageResponse.request(page, size, newestFirst)), r -> toDto(r, null));
    }

    @Transactional(readOnly = true)
    public SyncRunDto get(Long id) {
        SyncRun run = runs.findById(id).orElseThrow(() -> ApiException.notFound("Sync run", id));
        List<StatementResult> statements = run.getStatements().stream()
                .map(s -> new StatementResult(s.getTable(), s.getSql(), s.isSuccess(), s.getError(), s.getDurationMs()))
                .toList();
        return toDto(run, statements);
    }

    private static SyncRunDto toDto(SyncRun r, List<StatementResult> statements) {
        return new SyncRunDto(
                r.getId(),
                r.getSourceConnectionName(),
                r.getSourceType(),
                r.getSourceSchema(),
                r.getTargetConnectionName(),
                r.getTargetType(),
                r.getTargetSchema(),
                r.getPhase(),
                r.getStrategy(),
                r.getTables(),
                r.getExecuted(),
                r.getFailed(),
                r.getSkipped(),
                r.getStatus(),
                r.getStartedBy(),
                r.getStartedAt(),
                r.getDurationMs(),
                statements);
    }
}
