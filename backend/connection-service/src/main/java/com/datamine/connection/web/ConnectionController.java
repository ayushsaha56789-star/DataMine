package com.datamine.connection.web;

import com.datamine.connection.dto.ConnectionDtos.ConnectionDto;
import com.datamine.connection.dto.ConnectionDtos.ConnectionRequest;
import com.datamine.connection.dto.ConnectionDtos.ConnectionStats;
import com.datamine.connection.dto.ConnectionDtos.OnSave;
import com.datamine.connection.dto.ConnectionDtos.TestResult;
import com.datamine.connection.dto.ConnectionDtos.TypeInfo;
import com.datamine.connection.service.ConnectionService;

import jakarta.validation.Valid;
import jakarta.validation.groups.Default;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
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

/** Connection profiles. Reading needs CONNECTION_READ, changes and draft tests CONNECTION_WRITE. */
@RestController
@RequestMapping("/api/connections")
public class ConnectionController {

    private static final String CAN_READ = "hasAuthority('CONNECTION_READ')";
    private static final String CAN_WRITE = "hasAuthority('CONNECTION_WRITE')";
    private static final String CAN_USE = "hasAuthority('CONNECTION_USE')";

    private final ConnectionService connections;

    public ConnectionController(ConnectionService connections) {
        this.connections = connections;
    }

    /** The supported engines with their form defaults; any signed-in user. */
    @GetMapping("/types")
    public List<TypeInfo> types() {
        return connections.types();
    }

    @GetMapping
    @PreAuthorize(CAN_READ)
    public List<ConnectionDto> list(
            @RequestParam(required = false) String search,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) String environment) {
        return connections.list(search, type, environment);
    }

    @GetMapping("/stats")
    @PreAuthorize(CAN_READ)
    public ConnectionStats stats() {
        return connections.stats();
    }

    @GetMapping("/{id}")
    @PreAuthorize(CAN_READ)
    public ConnectionDto get(@PathVariable String id) {
        return connections.get(id);
    }

    @PostMapping
    @PreAuthorize(CAN_WRITE)
    @ResponseStatus(HttpStatus.CREATED)
    public ConnectionDto create(@Validated({Default.class, OnSave.class}) @RequestBody ConnectionRequest request) {
        return connections.create(request);
    }

    @PutMapping("/{id}")
    @PreAuthorize(CAN_WRITE)
    public ConnectionDto update(
            @PathVariable String id, @Validated({Default.class, OnSave.class}) @RequestBody ConnectionRequest request) {
        return connections.update(id, request);
    }

    @DeleteMapping("/{id}")
    @PreAuthorize(CAN_WRITE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String id) {
        connections.delete(id);
    }

    /** Tests the connection form without saving it (the name may still be empty). */
    @PostMapping("/test")
    @PreAuthorize(CAN_WRITE)
    public TestResult testDraft(
            @Valid @RequestBody ConnectionRequest request, @RequestParam(required = false) String connectionId) {
        return connections.testDraft(request, connectionId);
    }

    /** Tests a saved connection and stores the outcome on it. */
    @PostMapping("/{id}/test")
    @PreAuthorize(CAN_USE)
    public TestResult test(@PathVariable String id) {
        return connections.testSaved(id);
    }
}
