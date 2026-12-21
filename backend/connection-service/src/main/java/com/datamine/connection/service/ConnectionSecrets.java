package com.datamine.connection.service;

import com.datamine.common.audit.AuditLogger;
import com.datamine.common.crypto.EncryptedValues;
import com.datamine.common.crypto.SecretCipher;
import com.datamine.connection.domain.ConnectionProfile;
import com.datamine.connection.repository.ConnectionRepository;

import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Keeps saved database passwords, and the values of sensitive driver properties, on the current encryption key (see
 * {@link EncryptedValues}): at start, and from Settings, System.
 */
@Service
public class ConnectionSecrets extends EncryptedValues<ConnectionProfile> {

    private final ConnectionRepository repository;

    public ConnectionSecrets(
            ConnectionRepository repository,
            SecretCipher cipher,
            AuditLogger audit,
            PlatformTransactionManager transactionManager) {
        super(cipher, audit, transactionManager, "connection", "connections", "saved passwords");
        this.repository = repository;
    }

    @Override
    protected List<ConnectionProfile> all() {
        return repository.findAll(Sort.by("name", "id"));
    }

    @Override
    protected Optional<ConnectionProfile> reload(ConnectionProfile profile) {
        return repository.findById(profile.getId());
    }

    @Override
    protected String name(ConnectionProfile profile) {
        return profile.getName();
    }

    @Override
    protected List<Sealed> sealed(ConnectionProfile p) {
        List<Sealed> sealed = new ArrayList<>();
        if (SecretCipher.isEncrypted(p.getPasswordSecret())) {
            sealed.add(new Sealed(
                    p.getPasswordSecret(), CredentialService.passwordContext(p.getId()), p::setPasswordSecret));
        }
        p.getProperties().forEach((key, value) -> {
            if (CredentialService.isSensitive(key) && SecretCipher.isEncrypted(value)) {
                sealed.add(new Sealed(value, CredentialService.propertyContext(p.getId(), key), moved -> {
                    Map<String, String> properties = new LinkedHashMap<>(p.getProperties());
                    properties.put(key, moved);
                    p.replaceProperties(properties);
                }));
            }
        });
        return sealed;
    }
}
