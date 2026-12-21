package com.datamine.common.retention;

import com.datamine.common.security.CurrentUser;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A service's retention settings and last clean-up, and a clean-up now (SYSTEM_MONITOR), at the path in
 * {@code datamine.retention.api}, for example {@code /api/auth/retention}.
 */
@RestController
@RequestMapping("${datamine.retention.api}")
@PreAuthorize("hasAuthority('SYSTEM_MONITOR')")
public class RetentionController {

    private final Retention retention;

    public RetentionController(Retention retention) {
        this.retention = retention;
    }

    @GetMapping
    public RetentionStatus status() {
        return retention.status();
    }

    /** Removes now, after archiving them, the records older than their setting allows. */
    @PostMapping("/run")
    public Retention.RetentionRun run() {
        return retention.run("admin", CurrentUser.username());
    }
}
