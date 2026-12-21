package com.datamine.common.crypto;

import java.util.List;

/**
 * Where a service's encrypted values stand against its keys, counted by what holds them (a connection, a webhook).
 *
 * @param keyId          the id of the current key, which new values record
 * @param olderKeys      how many older keys can still decrypt
 * @param current        items whose values are all on the current key
 * @param older          items that can be read but have a value on an older key (moved at the next start, or now)
 * @param unreadable     items with a value no key here can open: it must be entered again
 * @param unreadableNames names of those items, the first {@value #NAMES_SHOWN}
 */
public record EncryptionStatus(
        String keyId, int olderKeys, long current, long older, long unreadable, List<String> unreadableNames) {

    public static final int NAMES_SHOWN = 50;

    /** Counts items as they are checked. */
    public static final class Tally {
        private final SecretCipher cipher;
        private long current;
        private long older;
        private long unreadable;
        private final List<String> names = new java.util.ArrayList<>();

        public Tally(SecretCipher cipher) {
            this.cipher = cipher;
        }

        /** Counts one item from the worst of its values. */
        public void add(String name, SecretCipher.KeyUse worst) {
            switch (worst) {
                case CURRENT -> current++;
                case OLDER -> older++;
                case UNREADABLE -> {
                    unreadable++;
                    if (names.size() < NAMES_SHOWN) names.add(name);
                }
            }
        }

        public EncryptionStatus status() {
            return new EncryptionStatus(
                    cipher.keyId(), cipher.olderKeys(), current, older, unreadable, List.copyOf(names));
        }
    }

    /** The worse of two. */
    public static SecretCipher.KeyUse worse(SecretCipher.KeyUse a, SecretCipher.KeyUse b) {
        return a.ordinal() >= b.ordinal() ? a : b;
    }
}
