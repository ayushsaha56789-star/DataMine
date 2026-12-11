package com.datamine.dialect.model;

/** A table or view in a schema. {@code type} is {@code TABLE} or {@code VIEW}. */
public record TableRef(String schema, String name, String type, String remarks) {}
