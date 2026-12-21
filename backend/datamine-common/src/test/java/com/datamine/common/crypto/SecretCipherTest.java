package com.datamine.common.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.datamine.common.crypto.SecretCipher.KeyUse;
import com.datamine.common.crypto.SecretCipher.UnreadableSecretException;

import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.List;

class SecretCipherTest {

    private static final String KEY = "a-long-enough-test-passphrase";
    private static final String OTHER_KEY = "another-long-test-passphrase";
    private static final SecretCipher CIPHER = new SecretCipher(KEY);

    @Test
    void roundTripsAndNeverRepeatsTheCiphertext() {
        String a = CIPHER.encrypt("pässwörd 🔑", "connection:1:password");
        String b = CIPHER.encrypt("pässwörd 🔑", "connection:1:password");
        assertThat(a).startsWith("v2:" + CIPHER.keyId() + ":").isNotEqualTo(b).doesNotContain("pässwörd");
        assertThat(SecretCipher.isEncrypted(a)).isTrue();
        assertThat(CIPHER.decrypt(a, "connection:1:password")).isEqualTo("pässwörd 🔑");
        assertThat(CIPHER.decrypt(b, "connection:1:password")).isEqualTo("pässwörd 🔑");
        assertThat(CIPHER.needsNewKey(a)).isFalse();
        assertThat(CIPHER.encrypt(null, "x")).isNull();
    }

    @Test
    void aValueOnlyOpensForItsOwnConnectionAndKey() {
        String sealed = CIPHER.encrypt("secret", "connection:1:password");
        assertThatThrownBy(() -> CIPHER.decrypt(sealed, "connection:2:password"))
                .isInstanceOf(UnreadableSecretException.class);
        assertThatThrownBy(() -> new SecretCipher(OTHER_KEY).decrypt(sealed, "connection:1:password"))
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

    @Test
    void theKeyIdNamesAKeyWithoutRevealingIt() {
        assertThat(CIPHER.keyId()).hasSize(8).matches("[A-Za-z0-9_-]{8}").isEqualTo(new SecretCipher(KEY).keyId());
        assertThat(new SecretCipher(OTHER_KEY).keyId()).isNotEqualTo(CIPHER.keyId());
        assertThat(KEY).doesNotContain(CIPHER.keyId());
    }

    @Test
    void afterAKeyChangeOlderKeysStillDecryptAndValuesMoveToTheNewOne() {
        String saved = CIPHER.encrypt("p@ss", "connection:7:password");

        SecretCipher changed = new SecretCipher(OTHER_KEY, List.of(KEY));
        assertThat(changed.olderKeys()).isEqualTo(1);
        assertThat(changed.decrypt(saved, "connection:7:password")).isEqualTo("p@ss");
        assertThat(changed.needsNewKey(saved)).isTrue();
        assertThat(changed.use(saved, "connection:7:password")).isEqualTo(KeyUse.OLDER);

        String moved = changed.reencrypt(saved, "connection:7:password");
        assertThat(moved).startsWith("v2:" + changed.keyId() + ":");
        assertThat(changed.needsNewKey(moved)).isFalse();
        assertThat(changed.use(moved, "connection:7:password")).isEqualTo(KeyUse.CURRENT);
        assertThat(changed.reencrypt(moved, "connection:7:password")).isSameAs(moved);
        // the old key can go once every value has moved
        assertThat(new SecretCipher(OTHER_KEY).decrypt(moved, "connection:7:password"))
                .isEqualTo("p@ss");
    }

    @Test
    void aValueOnAKeyThisInstallationDoesNotHaveIsUnreadableAndSaysWhichKey() {
        String saved = CIPHER.encrypt("p@ss", "c");
        SecretCipher other = new SecretCipher(OTHER_KEY);
        assertThatThrownBy(() -> other.decrypt(saved, "c"))
                .isInstanceOf(UnreadableSecretException.class)
                .hasMessageContaining("key id " + CIPHER.keyId());
        assertThat(other.use(saved, "c")).isEqualTo(KeyUse.UNREADABLE);
        assertThatThrownBy(() -> other.reencrypt(saved, "c")).isInstanceOf(UnreadableSecretException.class);
    }

    @Test
    void valuesSavedByDataMine11AreReadWithEveryKeyAndThe11DevelopmentKey() {
        String withCurrent = v1(KEY, "one", "c");
        String withOlder = v1(OTHER_KEY, "two", "c");
        String withDevelopment = v1(SecretCipher.DEVELOPMENT_KEY, "three", "c");
        String withUnknown = v1("a-key-nobody-has-any-more", "four", "c");

        SecretCipher cipher = new SecretCipher(KEY, List.of(OTHER_KEY));
        assertThat(cipher.decrypt(withCurrent, "c")).isEqualTo("one");
        assertThat(cipher.decrypt(withOlder, "c")).isEqualTo("two");
        assertThat(cipher.decrypt(withDevelopment, "c")).isEqualTo("three");
        assertThatThrownBy(() -> cipher.decrypt(withUnknown, "c")).isInstanceOf(UnreadableSecretException.class);
        assertThatThrownBy(() -> cipher.decrypt(withDevelopment, "another context"))
                .isInstanceOf(UnreadableSecretException.class);

        // they carry no key id, so all of them move, even the one on the current key
        for (String v : List.of(withCurrent, withOlder, withDevelopment)) {
            assertThat(cipher.needsNewKey(v)).isTrue();
            assertThat(cipher.use(v, "c")).isEqualTo(KeyUse.OLDER);
            assertThat(cipher.reencrypt(v, "c")).startsWith("v2:" + cipher.keyId() + ":");
        }
        assertThat(cipher.use(withUnknown, "c")).isEqualTo(KeyUse.UNREADABLE);
    }

    @Test
    void theDevelopmentKeyNeverEncrypts() {
        SecretCipher cipher = new SecretCipher(KEY);
        String saved = cipher.encrypt("x", "c");
        assertThat(saved).doesNotContain(new SecretCipher(SecretCipher.DEVELOPMENT_KEY).keyId());
        assertThat(cipher.olderKeys()).isZero();
    }

    @Test
    void blankOldKeysAndCopiesOfTheCurrentOneAreLeftOut() {
        SecretCipher cipher = new SecretCipher(KEY, List.of(" ", KEY, OTHER_KEY, OTHER_KEY));
        assertThat(cipher.olderKeys()).isEqualTo(1);
    }

    /** A value as DataMine 1.0 and 1.1 stored it: {@code v1:} and no key id. */
    private static String v1(String key, String plaintext, String context) {
        return LegacyValues.v1(key, plaintext, context);
    }
}
