package com.datamine.connection.web;

import com.datamine.connection.dto.ExplorerDtos.PreviewData;
import com.datamine.connection.dto.ExplorerDtos.RowCount;
import com.datamine.connection.dto.ExplorerDtos.TableDetail;
import com.datamine.connection.dto.ExplorerDtos.TableSummary;
import com.datamine.connection.service.ExplorerService;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The metadata explorer and data preview of a saved connection (CONNECTION_USE). */
@RestController
@RequestMapping("/api/connections/{id}")
@PreAuthorize("hasAuthority('CONNECTION_USE')")
public class ExplorerController {

    private final ExplorerService explorer;

    public ExplorerController(ExplorerService explorer) {
        this.explorer = explorer;
    }

    @GetMapping("/schemas")
    public List<String> schemas(@PathVariable String id, @RequestParam(defaultValue = "false") boolean includeSystem) {
        return explorer.schemas(id, includeSystem);
    }

    @GetMapping("/tables")
    public List<TableSummary> tables(@PathVariable String id, @RequestParam(required = false) String schema) {
        return explorer.tables(id, schema);
    }

    @GetMapping("/tables/detail")
    public TableDetail detail(
            @PathVariable String id,
            @RequestParam(required = false) String schema,
            @RequestParam(required = false) String table) {
        return explorer.detail(id, schema, table);
    }

    @GetMapping("/tables/preview")
    public PreviewData preview(
            @PathVariable String id,
            @RequestParam(required = false) String schema,
            @RequestParam(required = false) String table,
            @RequestParam(required = false) Integer limit) {
        return explorer.preview(id, schema, table, limit);
    }

    @GetMapping("/tables/count")
    public RowCount count(
            @PathVariable String id,
            @RequestParam(required = false) String schema,
            @RequestParam(required = false) String table) {
        return explorer.count(id, schema, table);
    }
}
