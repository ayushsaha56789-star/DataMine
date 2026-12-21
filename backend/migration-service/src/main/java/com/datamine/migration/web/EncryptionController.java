package com.datamine.migration.web;

import com.datamine.common.crypto.EncryptionStatus;
import com.datamine.common.crypto.ReEncryption;
import com.datamine.migration.service.WebhookSecrets;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which key webhook addresses and signing secrets are encrypted with (SYSTEM_MONITOR). Moving them to the current key
 * changes no address or secret, only the key that protects it.
 */
@RestController
@RequestMapping("/api/integrations/encryption")
@PreAuthorize("hasAuthority('SYSTEM_MONITOR')")
public class EncryptionController {

    private final WebhookSecrets secrets;

    public EncryptionController(WebhookSecrets secrets) {
        this.secrets = secrets;
    }

    @GetMapping
    public EncryptionStatus status() {
        return secrets.status();
    }

    /** Encrypts again, with the current key, every webhook address and secret that is on an older one. */
    @PostMapping("/re-encrypt")
    public ReEncryption reencrypt() {
        return secrets.reencryptNow();
    }
}
