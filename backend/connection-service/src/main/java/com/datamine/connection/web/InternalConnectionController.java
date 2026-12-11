package com.datamine.connection.web;

import com.datamine.connection.dto.ConnectionDtos.InternalConnection;
import com.datamine.connection.service.CredentialService;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Credentials for the schema and migration services. Two checks apply: the shared {@code X-Internal-Key}
 * (the gateway never routes {@code /internal/**}) and the relayed token of the user who asked, who needs
 * CONNECTION_USE.
 */
@RestController
@RequestMapping("/internal/connections")
public class InternalConnectionController {

    private final CredentialService credentials;

    public InternalConnectionController(CredentialService credentials) {
        this.credentials = credentials;
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('CONNECTION_USE')")
    public ResponseEntity<InternalConnection> get(@PathVariable String id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(credentials.internal(id));
    }
}
