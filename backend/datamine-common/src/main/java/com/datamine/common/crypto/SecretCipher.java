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
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

/**
 * Encrypts stored secrets (connection passwords, sensitive driver properties, webhook addresses and signing
 * secrets) with AES-256-GCM. connection-service and migration-service use it with the same keys
 * ({@code DATAMINE_ENCRYPTION_KEY}, older ones in {@code DATAMINE_ENCRYPTION_OLD_KEYS}).
 *
 * <p>Stored form: {@code v2:<key id>:} + base64(12-byte random IV + ciphertext + 16-byte tag), where the key id names
 * the key that encrypted the value. Each value is bound to a context string (the profile id, plus the property name
 * for properties) as additional authenticated data, so a value copied to another row or field fails to decrypt
 * instead of leaking into the wrong connection.
 *
 * <p>New values are encrypted with the current key. Older keys still decrypt, so the key can change without losing
 * a value: {@link #needsNewKey} tells which values to encrypt again. Values saved by DataMine 1.0 and 1.1 ({@code v1:},
 * no key id) are tried with every key, and with 1.1's development key last, which is never used to encrypt: an
 * installation that ran on it moves to a key of its own without anyone typing a password again.
 */
public final class SecretCipher {

    private static final String V1 = "v1:";
    private static final String V2 = "v2:";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final int KEY_BYTES = 32;
    private static final int MIN_PASSPHRASE = 16;
    private static final int KEY_ID_LENGTH = 8;
    private static final int PBKDF2_ITERATIONS = 310_000;
    private static final byte[] PBKDF2_SALT = "datamine/connection-secrets/v1".getBytes(StandardCharsets.UTF_8);

    /** DataMine 1.1's development key: still decrypts what was saved with it, never encrypts. */
    static final String DEVELOPMENT_KEY = "dev-only-encryption-key-change-me";

    /** Thrown when a stored value cannot be decrypted, usually because the encryption key was changed. */
    public static class UnreadableSecretException extends RuntimeException {
        UnreadableSecretException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Where a stored value stands against the keys. */
    public enum KeyUse {
        /** Encrypted with the current key. */
        CURRENT,
        /** Readable, but encrypted with an older key or saved before values recorded their key. */
        OLDER,
        /** No key this installation has opens it. */
        UNREADABLE
    }

    private record Key(String id, SecretKey secret) {
        static Key of(SecretKey secret) {
            return new Key(keyId(secret), secret);
        }
    }

    /** Derived on first use only: PBKDF2 takes a moment, and most installations never need it. */
    private static final class Development {
        static final Key KEY = Key.of(deriveKey(DEVELOPMENT_KEY));
    }

    private final Key current;
    private final List<Key> older;
    private final SecureRandom random = new SecureRandom();

    public SecretCipher(String configuredKey) {
        this(configuredKey, List.of());
    }

    /**
     * @param configuredKey the key new values are encrypted with
     * @param oldKeys       keys that only decrypt (blank ones and copies of the current key are left out)
     */
    public SecretCipher(String configuredKey, Collection<String> oldKeys) {
        this.current = Key.of(deriveKey(configuredKey));
        List<Key> keys = new ArrayList<>();
        for (String old : oldKeys == null ? List.<String>of() : oldKeys) {
            if (old == null || old.isBlank()) continue;
            Key key = Key.of(deriveKey(old));
            if (!key.id().equals(current.id()) && keys.stream().noneMatch(k -> k.id().equals(key.id()))) {
                keys.add(key);
            }
        }
        this.older = List.copyOf(keys);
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

    /** Eight characters that name a key without revealing it: the start of a hash of the key. */
    static String keyId(SecretKey key) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update("datamine-key-id:".getBytes(StandardCharsets.UTF_8));
            byte[] hash = sha.digest(key.getEncoded());
            return Base64.getUrlEncoder().withoutPadding().encodeToString(hash).substring(0, KEY_ID_LENGTH);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    /** The current key's id, as new values record it. */
    public String keyId() {
        return current.id();
    }

    /** How many older keys this cipher can still decrypt with. */
    public int olderKeys() {
        return older.size();
    }

    public static boolean isEncrypted(String value) {
        return value != null && (value.startsWith(V2) || value.startsWith(V1));
    }

    /** True for an encrypted value that is not on the current key: encrypt it again ({@link #reencrypt}). */
    public boolean needsNewKey(String stored) {
        return isEncrypted(stored) && !stored.startsWith(V2 + current.id() + ":");
    }

    public String encrypt(String plaintext, String context) {
        if (plaintext == null) return null;
        try {
            byte[] iv = new byte[IV_BYTES];
            random.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, current.secret(), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(context));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = ByteBuffer.allocate(iv.length + sealed.length)
                    .put(iv)
                    .put(sealed)
                    .array();
            return V2 + current.id() + ":" + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    public String decrypt(String stored, String context) {
        if (stored == null) return null;
        if (stored.startsWith(V2)) {
            int colon = stored.indexOf(':', V2.length());
            if (colon < 0) throw new UnreadableSecretException("The stored value has no key id", null);
            String id = stored.substring(V2.length(), colon);
            Key key = byId(id);
            if (key == null) {
                throw new UnreadableSecretException(
                        "The stored value was encrypted with a key this installation does not have (key id " + id + ")",
                        null);
            }
            return open(key, payload(stored.substring(colon + 1)), context);
        }
        if (stored.startsWith(V1)) {
            byte[] payload = payload(stored.substring(V1.length()));
            UnreadableSecretException last = null;
            List<Key> keys = new ArrayList<>(older.size() + 2);
            keys.add(current);
            keys.addAll(older);
            for (Key key : keys) {
                try {
                    return open(key, payload, context);
                } catch (UnreadableSecretException e) {
                    last = e;
                }
            }
            try {
                return open(Development.KEY, payload, context);
            } catch (UnreadableSecretException e) {
                throw last;
            }
        }
        throw new UnreadableSecretException("The stored value is not encrypted", null);
    }

    /**
     * The value encrypted with the current key, or the same value when it already is.
     *
     * @throws UnreadableSecretException when no key opens it
     */
    public String reencrypt(String stored, String context) {
        return needsNewKey(stored) ? encrypt(decrypt(stored, context), context) : stored;
    }

    /** Where an encrypted value stands; a value on the current key is not opened. */
    public KeyUse use(String stored, String context) {
        if (!needsNewKey(stored)) return KeyUse.CURRENT;
        try {
            decrypt(stored, context);
            return KeyUse.OLDER;
        } catch (UnreadableSecretException e) {
            return KeyUse.UNREADABLE;
        }
    }

    private Key byId(String id) {
        if (current.id().equals(id)) return current;
        for (Key key : older) {
            if (key.id().equals(id)) return key;
        }
        return null;
    }

    private static byte[] payload(String base64) {
        try {
            byte[] in = Base64.getDecoder().decode(base64);
            if (in.length < IV_BYTES + TAG_BITS / 8)
                throw new UnreadableSecretException("The stored value is cut", null);
            return in;
        } catch (IllegalArgumentException e) {
            throw new UnreadableSecretException("The stored value cannot be decrypted", e);
        }
    }

    private static String open(Key key, byte[] in, String context) {
        try {
            Cipher cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key.secret(), new GCMParameterSpec(TAG_BITS, in, 0, IV_BYTES));
            cipher.updateAAD(aad(context));
            byte[] plain = cipher.doFinal(in, IV_BYTES, in.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (AEADBadTagException e) {
            throw new UnreadableSecretException("The stored value does not match the encryption key", e);
        } catch (GeneralSecurityException e) {
            throw new UnreadableSecretException("The stored value cannot be decrypted", e);
        }
    }

    private static byte[] aad(String context) {
        return ("datamine:" + (context == null ? "" : context)).getBytes(StandardCharsets.UTF_8);
    }
}
