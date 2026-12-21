package com.datamine.common.backup;

import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /internal/backup?name=<backup>}: a copy of the service's H2 database while it runs, for
 * {@code scripts/backup.sh} and {@code backup.ps1}. Internal: the gateway does not route it, and it needs the
 * installation's internal key ({@code X-Internal-Key}), which those scripts read from the key file.
 */
@RestController
public class BackupController {

    private final H2Backup backup;

    public BackupController(H2Backup backup) {
        this.backup = backup;
    }

    @PostMapping("/internal/backup")
    public H2Backup.Result backup(@RequestParam String name) {
        return backup.backup(name);
    }
}
