package com.datamine.connection.web;

import com.datamine.common.crypto.EncryptionStatus;
import com.datamine.common.crypto.ReEncryption;
import com.datamine.connection.service.ConnectionSecrets;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Which key the saved passwords are encrypted with (SYSTEM_MONITOR). Moving them to the current key changes no
 * password, only the key that protects it.
 */
@RestController
@RequestMapping("/api/connections/encryption")
@PreAuthorize("hasAuthority('SYSTEM_MONITOR')")
public class EncryptionController {

    private final ConnectionSecrets secrets;

    public EncryptionController(ConnectionSecrets secrets) {
        this.secrets = secrets;
    }

    @GetMapping
    public EncryptionStatus status() {
        return secrets.status();
    }

    /** Encrypts again, with the current key, every saved password that is on an older one. */
    @PostMapping("/re-encrypt")
    public ReEncryption reencrypt() {
        return secrets.reencryptNow();
    }
}
