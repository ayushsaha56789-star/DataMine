package com.datamine.connection.service;

import com.datamine.common.crypto.SecretCipher;
import com.datamine.common.crypto.SecretCipher.UnreadableSecretException;
import com.datamine.common.web.ApiException;
import com.datamine.connection.domain.ConnectionDraft;
import com.datamine.connection.domain.ConnectionProfile;
import com.datamine.connection.dto.ConnectionDtos.InternalConnection;
import com.datamine.connection.repository.ConnectionRepository;
import com.datamine.dialect.ConnectionSpec;
import com.datamine.dialect.jdbc.JdbcUrls;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * The only place where connection secrets are encrypted and decrypted. The password and the values of sensitive
 * driver properties (names containing password, secret, passphrase, token or credential) are stored encrypted and
 * shown as {@code ********}.
 */
@Service
public class CredentialService {

    private static final String[] SENSITIVE_FRAGMENTS = {"password", "secret", "passphrase", "token", "credential"};

    private final ConnectionRepository repository;
    private final SecretCipher cipher;

    public CredentialService(ConnectionRepository repository, SecretCipher cipher) {
        this.repository = repository;
        this.cipher = cipher;
    }

    public static boolean isSensitive(String propertyKey) {
        String k = propertyKey.toLowerCase(Locale.ROOT);
        for (String fragment : SENSITIVE_FRAGMENTS) {
            if (k.contains(fragment)) return true;
        }
        return false;
    }

    /** Stored properties as the UI sees them: sensitive values masked, sorted by name. */
    public static Map<String, String> masked(Map<String, String> stored) {
        Map<String, String> out = new TreeMap<>();
        stored.forEach((k, v) -> out.put(k, isSensitive(k) ? ConnectionDraft.MASK : v));
        return out;
    }

    public String encryptPassword(String connectionId, String password) {
        return password == null ? null : cipher.encrypt(password, passwordContext(connectionId));
    }

    /**
     * Properties to store for a profile: sensitive values are encrypted, and a masked value keeps the stored one.
     *
     * @param stored the profile's current stored properties (empty for a new profile)
     */
    public Map<String, String> sealProperties(
            String connectionId, Map<String, String> draft, Map<String, String> stored) {
        Map<String, String> sealed = new LinkedHashMap<>();
        draft.forEach((key, value) -> {
            if (!isSensitive(key)) {
                sealed.put(key, value);
            } else if (ConnectionDraft.MASK.equals(value)) {
                String existing = stored.get(key);
                if (existing == null) throw maskedWithoutValue(key);
                sealed.put(key, existing);
            } else {
                sealed.put(key, cipher.encrypt(value, propertyContext(connectionId, key)));
            }
        });
        return sealed;
    }

    /** A saved profile with its secrets decrypted. */
    @Transactional(readOnly = true)
    public ResolvedConnection resolve(String id) {
        ConnectionProfile p = find(id);
        ConnectionSpec spec = new ConnectionSpec(
                p.getType(),
                p.getHost(),
                p.getPort(),
                p.getDatabase(),
                p.getUsername(),
                decryptPassword(p),
                p.isSsl(),
                p.getOracleConnectMode(),
                p.getJdbcUrlOverride(),
                decryptProperties(p, p.getProperties()));
        return new ResolvedConnection(p.getId(), p.getName(), spec, p.getDefaultSchema());
    }

    /**
     * A draft from the connection form, ready to test. With {@code connectionId} (edit form) a missing password
     * and masked property values are taken from the saved profile.
     */
    @Transactional(readOnly = true)
    public ResolvedConnection resolveDraft(ConnectionDraft draft, String connectionId) {
        ConnectionProfile saved = connectionId == null || connectionId.isBlank() ? null : find(connectionId.trim());
        String password = draft.password();
        if (password == null && saved != null) password = decryptPassword(saved);
        Map<String, String> properties = new LinkedHashMap<>();
        draft.properties().forEach((key, value) -> {
            if (isSensitive(key) && ConnectionDraft.MASK.equals(value)) {
                String existing = saved == null ? null : saved.getProperties().get(key);
                if (existing == null) throw maskedWithoutValue(key);
                properties.put(key, decrypt(saved, existing, propertyContext(saved.getId(), key)));
            } else {
                properties.put(key, value);
            }
        });
        ConnectionSpec spec = new ConnectionSpec(
                draft.type(),
                draft.host(),
                draft.port(),
                draft.database(),
                draft.username(),
                password,
                draft.ssl(),
                draft.oracleConnectMode(),
                draft.jdbcUrlOverride(),
                properties);
        String name = draft.name() != null
                ? draft.name()
                : saved != null ? saved.getName() : draft.host() != null ? draft.host() : "custom URL";
        return new ResolvedConnection(saved == null ? null : saved.getId(), name, spec, draft.defaultSchema());
    }

    /** Full credentials for another DataMine service. */
    @Transactional(readOnly = true)
    public InternalConnection internal(String id) {
        ResolvedConnection rc = resolve(id);
        ConnectionSpec s = rc.spec();
        return new InternalConnection(
                rc.id(),
                rc.name(),
                s.type(),
                s.host(),
                s.effectivePort(),
                s.database(),
                s.username(),
                s.password(),
                rc.defaultSchema(),
                s.ssl(),
                s.oracleConnectMode(),
                s.jdbcUrlOverride(),
                s.properties(),
                JdbcUrls.build(s));
    }

    private ConnectionProfile find(String id) {
        return repository.findById(id).orElseThrow(() -> ApiException.notFound("Connection", id));
    }

    private String decryptPassword(ConnectionProfile p) {
        return p.getPasswordSecret() == null ? null : decrypt(p, p.getPasswordSecret(), passwordContext(p.getId()));
    }

    private Map<String, String> decryptProperties(ConnectionProfile p, Map<String, String> stored) {
        Map<String, String> plain = new LinkedHashMap<>();
        stored.forEach((key, value) -> plain.put(
                key,
                isSensitive(key) && SecretCipher.isEncrypted(value)
                        ? decrypt(p, value, propertyContext(p.getId(), key))
                        : value));
        return plain;
    }

    private String decrypt(ConnectionProfile p, String stored, String context) {
        try {
            return cipher.decrypt(stored, context);
        } catch (UnreadableSecretException e) {
            throw ApiException.conflict("The saved password of connection '" + p.getName() + "' cannot be decrypted:"
                    + " it was saved with an encryption key this installation does not have. Edit the connection and"
                    + " enter the password again, or add that key to DATAMINE_ENCRYPTION_OLD_KEYS and restart.");
        }
    }

    private static ApiException maskedWithoutValue(String key) {
        return ApiException.invalid(Map.of("properties", "Enter a value for " + key));
    }

    static String passwordContext(String connectionId) {
        return "connection:" + connectionId + ":password";
    }

    static String propertyContext(String connectionId, String key) {
        return "connection:" + connectionId + ":property:" + key;
    }
}
