package com.datamine.auth.web;

import com.datamine.auth.dto.SessionDtos.SessionStatus;
import com.datamine.auth.service.SessionService;
import com.datamine.common.web.ApiException;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * For the gateway, which asks before it lets a token through (and keeps the answer for a few seconds): is the
 * token's session still on, and which token version must it carry? Guarded by the internal key, like every
 * {@code /internal/} endpoint; the gateway never routes here.
 */
@RestController
@RequestMapping("/internal/auth/sessions")
public class InternalSessionController {

    private final SessionService sessions;

    public InternalSessionController(SessionService sessions) {
        this.sessions = sessions;
    }

    /** 404 when the session ended (signed out, ended, expired) or its user is disabled or gone. */
    @GetMapping("/{id}")
    public SessionStatus status(@PathVariable String id) {
        return sessions.status(id).orElseThrow(() -> ApiException.notFound("Session", id));
    }
}
