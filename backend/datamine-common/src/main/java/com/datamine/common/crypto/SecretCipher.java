package com.datamine.common.crypto;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Encrypts stored secrets (connection passwords, sensitive driver properties, webhook addresses and signing
 * secrets) with AES-256-GCM. connection-service and migration-service use it with the same key
 * ({@code DATAMINE_ENCRYPTION_KEY}); the salt keeps its first name so values saved before stay readable.
 *
 * <p>Stored form: {@code v1:} + base64(12-byte random IV + ciphertext + 16-byte tag). Each value is bound to a
 * context string (the profile id, plus the property name for properties) as additional authenticated data, so a
 * value copied to another row or field fails to decrypt instead of leaking into the wrong connection.
 */
public final class SecretCipher {

    private static final String PREFIX = "v1:";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;
    private static final int MIN_PASSPHRASE = 16;
    private static final int PBKDF2_ITERATIONS = 310_000;
    private static final byte[] PBKDF2_SALT = "datamine/connection-secrets/v1".getBytes(StandardCharsets.UTF_8);

    /** Thrown when a stored value cannot be decrypted, usually because the encryption key was changed. */
    public static class UnreadableSecretException extends RuntimeException {
        UnreadableSecretException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(String configuredKey) {
        this.key = deriveKey(configuredKey);
    }

    /**
     * A base64 value that decodes to exactly 32 bytes is used as the key itself; anything else is a passphrase
     * stretched with PBKDF2-HMAC-SHA256.
     */
    static SecretKey deriveKey(String configured) {
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(
                    "Set DATAMINE_ENCRYPTION_KEY: it encrypts saved database passwords and webhook addresses");
        }
        String value = configured.trim();
        try {
            byte[] raw = Base64.getDecoder().decode(value);
            if (raw.length == KEY_BYTES) return new SecretKeySpec(raw, "AES");
        } catch (IllegalArgumentException notBase64) {
            // a passphrase
        }
        if (value.length() < MIN_PASSPHRASE) {
            throw new IllegalStateException("DATAMINE_ENCRYPTION_KEY must be a base64 32-byte key or a passphrase of at"
                    + " least " + MIN_PASSPHRASE + " characters");
        }
        try {
            PBEKeySpec spec = new PBEKeySpec(value.toCharArray(), PBKDF2_SALT, PBKDF2_ITERATIONS, KEY_BYTES * 8);
            byte[] raw = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                    .generateSecret(spec)
                    .getEncoded();
            spec.clearPassword();
            return new SecretKeySpec(raw, "AES");
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Cannot derive the encryption key", e);
        }
    }

    public static boolean isEncrypted(String value) {
        return value != null && value.startsWith(PREFIX);
    }

    public String encrypt(String plaintext, String context) {
        if (plaintext == null) return null;
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(context));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = ByteBuffer.allocate(iv.length + sealed.length)
                    .put(iv)
                    .put(sealed)
                    .array();
            return PREFIX + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public String decrypt(String stored, String context) {
        if (stored == null) return null;
        if (!isEncrypted(stored)) throw new UnreadableSecretException("The stored value is not encrypted", null);
        try {
            byte[] in = Base64.getDecoder().decode(stored.substring(PREFIX.length()));
            if (in.length < IV_BYTES + TAG_BITS / 8)
                throw new UnreadableSecretException("The stored value is cut", null);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
            cipher.updateAAD(aad(context));
            byte[] plain = cipher.doFinal(in, IV_BYTES, in.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (AEADBadTagException e) {
            throw new UnreadableSecretException("The stored value does not match the encryption key", e);
        } catch (IllegalArgumentException | GeneralSecurityException e) {
            throw new UnreadableSecretException("The stored value cannot be decrypted", e);
        }
    }

    private static byte[] aad(String context) {
        return ("datamine:" + (context == null ? "" : context)).getBytes(StandardCharsets.UTF_8);
    }
}
