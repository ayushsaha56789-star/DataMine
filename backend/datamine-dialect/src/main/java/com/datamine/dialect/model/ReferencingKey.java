package com.datamine.dialect.model;

/**
 * A foreign key on another table ({@code schema.table}) that points to the table it was read for. Its
 * {@code refSchema}/{@code refTable} are that table.
 */
public record ReferencingKey(String schema, String table, ForeignKeyMeta key) {}
