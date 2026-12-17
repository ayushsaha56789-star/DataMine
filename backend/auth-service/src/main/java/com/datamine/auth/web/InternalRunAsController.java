package com.datamine.auth.web;

import com.datamine.auth.dto.AuthDtos.RunAsGrant;
import com.datamine.auth.dto.AuthDtos.RunAsRequest;
import com.datamine.auth.service.RunAsService;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Tokens for DataMine services acting for a user (scheduled runs). Not routed by the gateway; protected by the
 * internal key ({@code X-Internal-Key}). {@code 404}: the user no longer exists, {@code 409}: disabled,
 * {@code 403}: a permission asked for is missing.
 */
@RestController
@RequestMapping("/internal/auth")
public class InternalRunAsController {

    private final RunAsService runAs;

    public InternalRunAsController(RunAsService runAs) {
        this.runAs = runAs;
    }

    @PostMapping("/run-as")
    public RunAsGrant runAs(@RequestBody RunAsRequest request) {
        return runAs.grant(request);
    }
}
