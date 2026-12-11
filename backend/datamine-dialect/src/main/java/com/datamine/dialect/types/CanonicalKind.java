package com.datamine.dialect.types;

import java.util.EnumSet;
import java.util.Set;

/** Engine-neutral type families every native type is translated through. */
public enum CanonicalKind {
    BOOLEAN,
    TINYINT,
    SMALLINT,
    INTEGER,
    BIGINT,
    DECIMAL,
    REAL,
    DOUBLE,
    CHAR,
    VARCHAR,
    NCHAR,
    NVARCHAR,
    CLOB,
    NCLOB,
    BINARY,
    VARBINARY,
    BLOB,
    DATE,
    TIME,
    TIMESTAMP,
    TIMESTAMP_TZ,
    UUID,
    JSON,
    XML;

    private static final Set<CanonicalKind> INTEGRAL = EnumSet.of(TINYINT, SMALLINT, INTEGER, BIGINT);
    private static final Set<CanonicalKind> TEXT = EnumSet.of(CHAR, VARCHAR, NCHAR, NVARCHAR, CLOB, NCLOB);
    private static final Set<CanonicalKind> BINARY_KINDS = EnumSet.of(BINARY, VARBINARY, BLOB);
    private static final Set<CanonicalKind> TEMPORAL = EnumSet.of(DATE, TIME, TIMESTAMP, TIMESTAMP_TZ);
    /** Kinds that can't be part of an index or primary key on most engines. */
    private static final Set<CanonicalKind> LARGE = EnumSet.of(CLOB, NCLOB, BLOB, JSON, XML);

    public boolean isIntegral() {
        return INTEGRAL.contains(this);
    }

    public boolean isNumeric() {
        return INTEGRAL.contains(this) || this == DECIMAL || this == REAL || this == DOUBLE;
    }

    public boolean isText() {
        return TEXT.contains(this);
    }

    public boolean isBinary() {
        return BINARY_KINDS.contains(this);
    }

    public boolean isTemporal() {
        return TEMPORAL.contains(this);
    }

    public boolean isLarge() {
        return LARGE.contains(this);
    }

    public boolean hasLength() {
        return this == CHAR
                || this == VARCHAR
                || this == NCHAR
                || this == NVARCHAR
                || this == BINARY
                || this == VARBINARY;
    }
}
