package com.datamine.migration.batch;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.ValueBinder;
import com.datamine.dialect.data.Watermarks;
import com.datamine.dialect.types.CanonicalType;

import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * The rows an incremental copy reads in one run: values of {@code column} above {@code from} (the mark of the last
 * completed copy, null for the first) up to {@code to} (the highest value when the run was prepared). Fixing
 * {@code to} first means rows added during the copy wait for the next run instead of being half copied.
 *
 * @param inclusiveFrom rows equal to {@code from} are read again: with UPSERT this is harmless and catches rows
 *                      that got the same value just after the last copy read them
 */
record Window(String column, CanonicalType type, String from, String to, boolean inclusiveFrom) {

    /** The condition for the alias {@code t} of the select, count and max statements; null = every row. */
    String condition(Dialect dialect) {
        if (from == null && to == null) return null;
        return SqlBuilder.window(dialect, column, from != null, inclusiveFrom);
    }

    /** Binds the values of {@link #condition} starting at {@code index}; returns the next free index. */
    int bind(PreparedStatement ps, int index, Dialect dialect) throws SQLException {
        if (from == null && to == null) return index;
        ValueBinder binder = new ValueBinder(dialect);
        if (from != null) {
            binder.bind(ps, index++, Watermarks.decode(from, type.kind()), type, Integer.MIN_VALUE, false);
        }
        binder.bind(ps, index++, Watermarks.decode(to, type.kind()), type, Integer.MIN_VALUE, false);
        return index;
    }

    /** The mark once this window is copied completely. */
    String next() {
        return Watermarks.advance(from, to, type.kind());
    }

    /** For the log: which rows this run copies. */
    String describe() {
        if (from == null && to == null) return "Incremental by " + column + ": no values yet, so every row is copied";
        if (from == null) {
            return "Incremental by " + column + ": first copy, every row up to " + to + " (and rows without a value)";
        }
        if (to == null) return "Incremental by " + column + ": the source has no values now, nothing to copy";
        return "Incremental by " + column + ": rows " + (inclusiveFrom ? "from " : "after ") + from + " up to " + to;
    }
}
