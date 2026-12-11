package com.datamine.connection.service;

import com.datamine.dialect.ConnectionSpec;

/**
 * A connection ready to open: decrypted credentials in memory only. {@code name} is for messages; {@code id} is
 * null for an unsaved draft. {@link ConnectionSpec#toString()} hides the password.
 */
public record ResolvedConnection(String id, String name, ConnectionSpec spec, String defaultSchema) {}
