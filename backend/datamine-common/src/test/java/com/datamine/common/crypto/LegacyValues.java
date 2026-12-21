package com.datamine.common.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/** Encrypted values as DataMine 1.0 and 1.1 stored them ({@code v1:}, no key id), for tests in every service. */
public final class LegacyValues {

    /** DataMine 1.1's development key, which most 1.1 installations never changed. */
    public static final String DEVELOPMENT_KEY = SecretCipher.DEVELOPMENT_KEY;

    private LegacyValues() {}

    public static String v1(String key, String plaintext, String context) {
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, SecretCipher.deriveKey(key), new GCMParameterSpec(128, iv));
            cipher.updateAAD(("datamine:" + context).getBytes(StandardCharsets.UTF_8));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] out = ByteBuffer.allocate(iv.length + sealed.length)
                    .put(iv)
                    .put(sealed)
                    .array();
            return "v1:" + Base64.getEncoder().encodeToString(out);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
