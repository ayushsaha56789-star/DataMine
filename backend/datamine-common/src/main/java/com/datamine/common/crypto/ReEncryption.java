package com.datamine.common.crypto;

/**
 * What encrypting a service's values again with the current key did.
 *
 * @param moved  items whose values were moved to the current key
 * @param status where the values stand now
 */
public record ReEncryption(long moved, EncryptionStatus status) {}
