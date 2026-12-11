package com.datamine.connection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.connection.crypto.SecretCipher;
import com.datamine.connection.crypto.SecretCipher.UnreadableSecretException;

import org.junit.jupiter.api.Test;

import java.util.Base64;

class SecretCipherTest {

    private static final SecretCipher CIPHER = new SecretCipher("a-long-enough-test-passphrase");

    @Test
    void roundTripsAndNeverRepeatsTheCiphertext() {
        String a = CIPHER.encrypt("pässwörd 🔑", "connection:1:password");
        String b = CIPHER.encrypt("pässwörd 🔑", "connection:1:password");
        assertThat(a).startsWith("v1:").isNotEqualTo(b).doesNotContain("pässwörd");
        assertThat(SecretCipher.isEncrypted(a)).isTrue();
        assertThat(CIPHER.decrypt(a, "connection:1:password")).isEqualTo("pässwörd 🔑");
        assertThat(CIPHER.decrypt(b, "connection:1:password")).isEqualTo("pässwörd 🔑");
        assertThat(CIPHER.encrypt(null, "x")).isNull();
    }

    @Test
    void aValueOnlyOpensForItsOwnConnectionAndKey() {
        String sealed = CIPHER.encrypt("secret", "connection:1:password");
        assertThatThrownBy(() -> CIPHER.decrypt(sealed, "connection:2:password"))
                .isInstanceOf(UnreadableSecretException.class);
        assertThatThrownBy(
                        () -> new SecretCipher("another-long-test-passphrase").decrypt(sealed, "connection:1:password"))
                .isInstanceOf(UnreadableSecretException.class);
        String tampered = sealed.substring(0, sealed.length() - 3) + (sealed.endsWith("A") ? "BBB" : "AAA");
        assertThatThrownBy(() -> CIPHER.decrypt(tampered, "connection:1:password"))
                .isInstanceOf(UnreadableSecretException.class);
        assertThatThrownBy(() -> CIPHER.decrypt("plain text", "connection:1:password"))
                .isInstanceOf(UnreadableSecretException.class);
    }

    @Test
    void acceptsARawBase64KeyAndRefusesWeakKeys() {
        String raw = Base64.getEncoder().encodeToString(new byte[32]);
        SecretCipher cipher = new SecretCipher(raw);
        assertThat(cipher.decrypt(cipher.encrypt("x", "c"), "c")).isEqualTo("x");

        assertThatThrownBy(() -> new SecretCipher(" ")).hasMessageContaining("DATAMINE_ENCRYPTION_KEY");
        assertThatThrownBy(() -> new SecretCipher("short")).hasMessageContaining("at least 16");
    }
}
