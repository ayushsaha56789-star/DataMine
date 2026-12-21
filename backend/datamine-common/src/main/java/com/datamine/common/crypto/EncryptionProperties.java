package com.datamine.common.crypto;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * The keys of {@link SecretCipher} ({@code datamine.encryption.*}). The datamine-keys module sets them before the
 * application starts, from {@code DATAMINE_ENCRYPTION_KEY} and {@code DATAMINE_ENCRYPTION_OLD_KEYS}, their
 * {@code _FILE} forms, or the installation's key file.
 *
 * @param key     encrypts new values: a base64 32-byte key or a passphrase of at least 16 characters
 * @param oldKeys older keys, which only decrypt: values on them move to {@link #key} at start
 */
@ConfigurationProperties("datamine.encryption")
public record EncryptionProperties(String key, @DefaultValue List<String> oldKeys) {}
