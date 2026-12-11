package com.datamine.dialect.sync;

/** A foreign-key statement and the target table it changes. */
public record KeyStatement(String table, String sql) {}
