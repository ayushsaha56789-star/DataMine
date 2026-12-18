package com.datamine.migration.batch;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.ValueBinder;
import com.datamine.dialect.data.ValueReader;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.types.CanonicalKind;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.migration.domain.CompareMethod;
import com.datamine.migration.domain.CompareSample;
import com.datamine.migration.domain.CompareStatus;
import com.datamine.migration.service.JdbcSessions;
import com.datamine.migration.service.SqlGuard;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compares one table of a migration. The source rows are read as the copy reads them (same filter, row limit and
 * key order) and passed through the same column transforms; their target rows are looked up by primary key in
 * batches ({@code WHERE key IN (...)}) and compared column by column ({@link ValueComparator}). Target rows that no
 * source row asks for are extra: their number is the target's rows minus the rows found, and they are listed when
 * the key columns are copied unchanged. A table without a primary key is compared by its number of rows.
 */
final class TableComparer {

    /** Different rows kept to show, with their columns and both values. */
    static final int DIFFERENT_SAMPLES = 50;

    /** Missing rows, and extra rows, kept to show (keys only). */
    static final int KEY_SAMPLES = 20;

    private static final int MAX_BATCH = 500;
    private static final int LARGE_BATCH = 100;

    /** Bound values per lookup: SQL Server allows 2100. */
    private static final int MAX_PARAMETERS = 2000;

    /** Rows read between two looks at the stop flag when no batch completes (rows rejected by transforms). */
    private static final int STOP_CHECK_ROWS = 5000;

    /** Unmatched source rows × unclaimed target rows of a batch tried pair by pair (keys in another letter case). */
    private static final long LOOSE_PAIRS = 250_000;

    /** Where a table compare reports to. */
    interface Listener {

        /** Known before the first row is compared. */
        void started(CompareMethod method, long sourceRows, long targetRows);

        /** Called after every batch; the listener decides how often to record it. */
        void progress(long read, long matching, long missing, long different, long skipped);

        boolean stopRequested();
    }

    record Result(
            CompareMethod method,
            CompareStatus status,
            long read,
            long matching,
            long missing,
            long different,
            long extra,
            long skipped,
            Map<String, Long> columns,
            List<CompareSample> samples,
            String message) {

        static Result failed(String message) {
            return new Result(null, CompareStatus.FAILED, 0, 0, 0, 0, 0, 0, Map.of(), List.of(), message);
        }
    }

    private final RunContext ctx;
    private final TaskSnapshot task;
    private final JdbcSessions sessions;
    private final int timeoutSeconds;

    // the table, as the copy writes it
    private TableSetup setup;
    private TableMeta targetTable;
    private List<RowTransformer.OutputColumn> outputs;
    private String[] names;
    private CanonicalType[] types;
    private boolean[] notNull;
    private boolean[] compared;
    private int[] keys;
    private int[] selectIndex;
    private List<ColumnMeta> selectColumns;
    private CanonicalType[] selectTypes;
    private ValueComparator values;
    private ValueBinder targetBinder;

    // results
    private long read;
    private long matching;
    private long missing;
    private long different;
    private long skipped;
    private int differentShown;
    private int missingShown;
    private final Map<String, Long> columnCounts = new LinkedHashMap<>();
    private final List<CompareSample> samples = new ArrayList<>();

    TableComparer(RunContext ctx, TaskSnapshot task, JdbcSessions sessions, int timeoutSeconds) {
        this.ctx = ctx;
        this.task = task;
        this.sessions = sessions;
        this.timeoutSeconds = timeoutSeconds;
    }

    /**
     * @throws SQLException when a database cannot be read
     * @throws IllegalArgumentException when the table's column settings no longer fit the source table
     */
    Result compare(Listener listener) throws SQLException {
        int networkTimeoutMs = (int) Math.min(Integer.MAX_VALUE, timeoutSeconds * 1000L + 60_000);
        // the source streams its rows (no network timeout, no auto-commit: PostgreSQL needs that to stream)
        try (Connection src = sessions.open(ctx.source(), true, false, 0);
                Connection tgt = sessions.open(ctx.target(), true, true, networkTimeoutMs)) {
            try {
                return compare(src, tgt, listener);
            } finally {
                try {
                    src.rollback(); // nothing was changed; ends the read-only transaction
                } catch (SQLException ignored) {
                    // closing anyway
                }
            }
        }
    }

    private Result compare(Connection src, Connection tgt, Listener listener) throws SQLException {
        setup = TableSetup.load(src, ctx, task, null);
        Dialect source = ctx.sourceDialect();
        Dialect target = ctx.targetDialect();
        targetTable = new MetadataReader(tgt)
                .table(ctx.targetSchema(), task.targetTable())
                .orElse(null);
        if (targetTable == null) {
            return Result.failed(
                    "The target table " + ctx.targetSchema() + "." + task.targetTable() + " does not exist");
        }
        String problem = describeColumns(source, target);
        if (problem != null) return Result.failed(problem);

        long sourceRows = count(
                src,
                SqlBuilder.count(source, ctx.sourceSchema(), setup.source().name(), SqlGuard.wrap(task.whereClause())));
        if (task.rowLimit() != null) sourceRows = Math.min(sourceRows, task.rowLimit());
        long targetRows = count(tgt, SqlBuilder.count(target, ctx.targetSchema(), targetTable.name(), null));

        String noKeys = keyProblem();
        if (noKeys != null) {
            listener.started(CompareMethod.COUNT, sourceRows, targetRows);
            read = sourceRows;
            missing = Math.max(0, sourceRows - targetRows);
            long extra = Math.max(0, targetRows - sourceRows);
            return result(
                    CompareMethod.COUNT,
                    sourceRows == targetRows ? CompareStatus.EQUAL : CompareStatus.DIFFERENT,
                    extra,
                    noKeys);
        }

        listener.started(CompareMethod.KEYS, sourceRows, targetRows);
        if (compareRows(src, tgt, listener)) {
            return result(
                    CompareMethod.KEYS,
                    CompareStatus.STOPPED,
                    0,
                    "Stopped after " + read + (read == 1 ? " row" : " rows"));
        }
        long extra = Math.max(0, targetRows - matching - different);
        List<String> notes = new ArrayList<>();
        if (extra > 0) {
            String unlisted = extraUnlisted();
            if (unlisted != null) notes.add(unlisted);
            else if (listExtra(src, extra, listener)) {
                return result(
                        CompareMethod.KEYS, CompareStatus.STOPPED, extra, "Stopped while looking for the extra rows");
            }
        }
        if (skipped > 0) {
            notes.add(skipped
                    + (skipped == 1 ? " source row is rejected" : " source rows are rejected")
                    + " by the column settings; the copy skips them too");
        }
        boolean equal = missing == 0 && different == 0 && extra == 0;
        return result(
                CompareMethod.KEYS,
                equal ? CompareStatus.EQUAL : CompareStatus.DIFFERENT,
                extra,
                notes.isEmpty() ? null : String.join(". ", notes));
    }

    private Result result(CompareMethod method, CompareStatus status, long extra, String message) {
        return new Result(
                method,
                status,
                read,
                matching,
                missing,
                different,
                extra,
                skipped,
                Collections.unmodifiableMap(new LinkedHashMap<>(columnCounts)),
                List.copyOf(samples),
                message);
    }

    // ------------------------------------------------------------------ the table

    /** Finds the target column of every output column; returns why it cannot be compared, or null. */
    private String describeColumns(Dialect source, Dialect target) {
        outputs = setup.transformer().outputColumns();
        int n = outputs.size();
        names = new String[n];
        types = new CanonicalType[n];
        notNull = new boolean[n];
        compared = new boolean[n];
        selectIndex = new int[n];
        selectColumns = new ArrayList<>();
        List<CanonicalType> selected = new ArrayList<>();
        List<String> absent = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            RowTransformer.OutputColumn output = outputs.get(i);
            ColumnMeta column = targetTable.column(output.name()).orElse(null);
            selectIndex[i] = -1;
            if (column == null) {
                absent.add(output.name());
                continue;
            }
            names[i] = column.name();
            types[i] = target.toCanonical(column);
            notNull[i] = !column.nullable();
            // a computed time or UUID is new on every copy
            compared[i] = !(output.isComputed()
                    && (output.transforms().contains("NOW")
                            || output.transforms().contains("UUID")));
            if (compared[i]) {
                selectIndex[i] = selectColumns.size();
                selectColumns.add(column);
                selected.add(types[i]);
            }
        }
        if (!absent.isEmpty()) {
            return "The target table " + targetTable.name() + " has no column " + String.join(", ", absent);
        }
        selectTypes = selected.toArray(CanonicalType[]::new);
        keys = setup.outputKeyPositions().stream().mapToInt(Integer::intValue).toArray();
        values = new ValueComparator(source, target);
        targetBinder = new ValueBinder(target);
        return null;
    }

    /** Why rows cannot be matched by key (then only the numbers of rows are compared), or null. */
    private String keyProblem() {
        List<String> primaryKey = setup.source().primaryKey() == null
                ? List.of()
                : setup.source().primaryKey().columns();
        if (primaryKey.isEmpty()) return "No primary key: only the numbers of rows are compared";
        if (keys.length != primaryKey.size()) {
            return "The primary key is not copied in full: only the numbers of rows are compared";
        }
        return null;
    }

    /** Why extra rows are only counted, or null when they can be looked up on the source. */
    private String extraUnlisted() {
        if (task.rowLimit() != null) return "Extra rows are counted, not listed, because the table has a row limit";
        for (int k : keys) {
            if (outputs.get(k).isComputed() || !outputs.get(k).transforms().isEmpty()) {
                return "Extra rows are counted, not listed, because a key column is transformed";
            }
        }
        return null;
    }

    private int batchSize() {
        int size = Math.max(1, Math.min(MAX_BATCH, MAX_PARAMETERS / keys.length));
        return task.largeColumns() ? Math.min(size, LARGE_BATCH) : size;
    }

    private long count(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.setQueryTimeout(timeoutSeconds);
            try (ResultSet rs = st.executeQuery(sql)) {
                return rs.next() ? rs.getLong(1) : 0;
            }
        }
    }

    // ------------------------------------------------------------------ source rows against target rows

    /** @return true when stopped */
    private boolean compareRows(Connection src, Connection tgt, Listener listener) throws SQLException {
        CanonicalType[] readTypes = setup.readTypes().toArray(CanonicalType[]::new);
        int batchSize = batchSize();
        List<Object[]> batch = new ArrayList<>(batchSize);
        try (Statement st = src.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                Lookup lookup = new Lookup(tgt, batchSize)) {
            st.setFetchSize(ctx.options().getFetchSize());
            try (ResultSet rows = st.executeQuery(setup.selectSql())) {
                long sinceCheck = 0;
                while (rows.next()) {
                    read++;
                    Object[] expected = expectedRow(ValueReader.readRow(rows, readTypes));
                    if (expected == null) skipped++;
                    else batch.add(expected);
                    boolean full = batch.size() == batchSize;
                    if (full) {
                        match(batch, lookup.find(batch));
                        batch.clear();
                        listener.progress(read, matching, missing, different, skipped);
                    }
                    if (full || ++sinceCheck >= STOP_CHECK_ROWS) {
                        sinceCheck = 0;
                        if (listener.stopRequested()) return true;
                    }
                }
            }
            if (!batch.isEmpty()) match(batch, lookup.find(batch));
        }
        listener.progress(read, matching, missing, different, skipped);
        return false;
    }

    /** The row the copy writes, as the comparator compares it; null when the copy cannot write it either. */
    private Object[] expectedRow(Object[] sourceRow) {
        try {
            Object[] out = setup.transformer().apply(sourceRow);
            Object[] expected = new Object[out.length];
            for (int i = 0; i < out.length; i++) {
                if (compared[i]) expected[i] = values.expected(out[i], types[i], notNull[i]);
            }
            return expected;
        } catch (RuntimeException e) {
            return null; // a transform rejects it, or the target column cannot hold it
        }
    }

    /** Pairs the source rows of a batch with the target rows found for them. */
    private void match(List<Object[]> batch, List<Object[]> found) {
        Map<List<Object>, ArrayDeque<Object[]>> byKey = new HashMap<>();
        for (Object[] row : found) {
            byKey.computeIfAbsent(targetKey(row), k -> new ArrayDeque<>()).add(row);
        }
        List<Object[]> unmatched = new ArrayList<>();
        for (Object[] expected : batch) {
            ArrayDeque<Object[]> rows = byKey.get(expectedKey(expected));
            Object[] actual = rows == null ? null : rows.poll();
            if (actual == null) unmatched.add(expected);
            else compareRow(expected, actual);
        }
        if (unmatched.isEmpty()) return;
        // keys the database matched another way (letter case in a case-insensitive collation, rounded times)
        List<Object[]> rest = new ArrayList<>();
        byKey.values().forEach(rest::addAll);
        boolean loose = !rest.isEmpty() && (long) unmatched.size() * rest.size() <= LOOSE_PAIRS;
        for (Object[] expected : unmatched) {
            Object[] actual = loose ? takeLooseMatch(expected, rest) : null;
            if (actual == null) missing(expected);
            else compareRow(expected, actual);
        }
    }

    private Object[] takeLooseMatch(Object[] expected, List<Object[]> rest) {
        for (Iterator<Object[]> it = rest.iterator(); it.hasNext(); ) {
            Object[] row = it.next();
            boolean same = true;
            for (int k : keys) {
                same &= values.sameKey(expected[k], values.actual(row[selectIndex[k]], types[k]), types[k]);
            }
            if (same) {
                it.remove();
                return row;
            }
        }
        return null;
    }

    private void compareRow(Object[] expected, Object[] row) {
        List<CompareSample.Difference> shown = null;
        boolean differs = false;
        for (int i = 0; i < outputs.size(); i++) {
            if (!compared[i]) continue;
            Object actual = values.actual(row[selectIndex[i]], types[i]);
            if (values.same(expected[i], actual, types[i])) continue;
            differs = true;
            columnCounts.merge(names[i], 1L, Long::sum);
            if (differentShown < DIFFERENT_SAMPLES) {
                if (shown == null) shown = new ArrayList<>();
                shown.add(new CompareSample.Difference(
                        names[i], ValueComparator.display(expected[i]), ValueComparator.display(actual)));
            }
        }
        if (!differs) {
            matching++;
            return;
        }
        different++;
        if (shown != null) {
            differentShown++;
            samples.add(new CompareSample(CompareSample.DIFFERENT, describeKey(expected), List.copyOf(shown)));
        }
    }

    private void missing(Object[] expected) {
        missing++;
        if (missingShown < KEY_SAMPLES) {
            missingShown++;
            samples.add(new CompareSample(CompareSample.MISSING, describeKey(expected), List.of()));
        }
    }

    private List<Object> expectedKey(Object[] expected) {
        List<Object> key = new ArrayList<>(keys.length);
        for (int k : keys) key.add(values.key(expected[k], types[k]));
        return key;
    }

    private List<Object> targetKey(Object[] row) {
        List<Object> key = new ArrayList<>(keys.length);
        for (int k : keys) key.add(values.key(values.actual(row[selectIndex[k]], types[k]), types[k]));
        return key;
    }

    /** "id=42, line=3" (target column names). */
    private String describeKey(Object[] expected) {
        List<String> parts = new ArrayList<>(keys.length);
        for (int k : keys) parts.add(names[k] + "=" + ValueComparator.display(expected[k]));
        return String.join(", ", parts);
    }

    /** Finds the target rows of a batch of keys; a full batch reuses one prepared statement. */
    private final class Lookup implements AutoCloseable {

        private final Connection connection;
        private final int fullSize;
        private final List<String> keyNames = new ArrayList<>();
        private PreparedStatement full;

        Lookup(Connection connection, int fullSize) {
            this.connection = connection;
            this.fullSize = fullSize;
            for (int k : keys) keyNames.add(names[k]);
        }

        List<Object[]> find(List<Object[]> batch) throws SQLException {
            boolean reuse = batch.size() == fullSize;
            if (reuse && full == null) full = prepare(fullSize);
            PreparedStatement ps = reuse ? full : prepare(batch.size());
            try {
                int index = 1;
                for (Object[] row : batch) {
                    for (int k : keys) bindKey(ps, index++, row[k], types[k]);
                }
                List<Object[]> found = new ArrayList<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) found.add(ValueReader.readRow(rs, selectTypes));
                }
                return found;
            } finally {
                if (!reuse) ps.close();
            }
        }

        private PreparedStatement prepare(int rows) throws SQLException {
            Dialect target = ctx.targetDialect();
            String sql = SqlBuilder.select(
                    target,
                    ctx.targetSchema(),
                    targetTable.name(),
                    selectColumns,
                    List.of(selectTypes),
                    SqlBuilder.keyIn(target, keyNames, rows),
                    List.of(),
                    null);
            PreparedStatement ps = connection.prepareStatement(sql);
            ps.setQueryTimeout(timeoutSeconds);
            return ps;
        }

        @Override
        public void close() throws SQLException {
            if (full != null) full.close();
        }
    }

    /** Binds a key value; fixed-length text is padded, so engines that compare it unpadded (Oracle) find it. */
    private void bindKey(PreparedStatement ps, int index, Object value, CanonicalType type) throws SQLException {
        Object bound = value;
        boolean fixed = type.kind() == CanonicalKind.CHAR || type.kind() == CanonicalKind.NCHAR;
        if (fixed && value instanceof String s && type.length() != null && s.length() < type.length()) {
            bound = s + " ".repeat(type.length() - s.length());
        }
        targetBinder.bind(ps, index, bound, type, Integer.MIN_VALUE, true);
    }

    // ------------------------------------------------------------------ extra rows

    /**
     * Reads the target keys in order and looks them up on the source (with the table's filter) until the first
     * {@link #KEY_SAMPLES} extra rows, or all of them, are found.
     *
     * @return true when stopped
     */
    private boolean listExtra(Connection src, long extra, Listener listener) throws SQLException {
        long wanted = Math.min(extra, KEY_SAMPLES);
        Dialect source = ctx.sourceDialect();
        Dialect target = ctx.targetDialect();
        List<ColumnMeta> targetKeys = new ArrayList<>();
        List<CanonicalType> targetKeyTypes = new ArrayList<>();
        List<String> targetKeyNames = new ArrayList<>();
        List<ColumnMeta> sourceKeys = new ArrayList<>();
        List<CanonicalType> sourceKeyTypes = new ArrayList<>();
        List<String> sourceKeyNames = new ArrayList<>();
        for (int k : keys) {
            targetKeys.add(selectColumns.get(selectIndex[k]));
            targetKeyTypes.add(types[k]);
            targetKeyNames.add(names[k]);
            ColumnMeta column = outputs.get(k).source();
            sourceKeys.add(column);
            sourceKeyTypes.add(ctx.types().canonical(column));
            sourceKeyNames.add(column.name());
        }
        String keysInOrder = SqlBuilder.select(
                target, ctx.targetSchema(), targetTable.name(), targetKeys, targetKeyTypes, null, targetKeyNames, null);
        CanonicalType[] targetTypes = targetKeyTypes.toArray(CanonicalType[]::new);
        CanonicalType[] sourceTypes = sourceKeyTypes.toArray(CanonicalType[]::new);
        ValueBinder sourceBinder = new ValueBinder(source);
        int batchSize = batchSize();
        long found = 0;
        // a separate session: streaming needs auto-commit off on PostgreSQL
        try (Connection keysConnection = sessions.open(ctx.target(), true, false, 0);
                Statement st =
                        keysConnection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            st.setFetchSize(ctx.options().getFetchSize());
            try (ResultSet rs = st.executeQuery(keysInOrder)) {
                List<Object[]> batch = new ArrayList<>(batchSize);
                boolean more = true;
                while (more && found < wanted) {
                    more = rs.next();
                    if (more) {
                        Object[] row = ValueReader.readRow(rs, targetTypes);
                        for (int i = 0; i < row.length; i++) row[i] = values.actual(row[i], targetTypes[i]);
                        batch.add(row);
                    }
                    if (batch.size() == batchSize || (!more && !batch.isEmpty())) {
                        found += extraIn(
                                src, batch, sourceKeys, sourceTypes, sourceKeyNames, sourceBinder, wanted - found);
                        batch.clear();
                        if (listener.stopRequested()) return true;
                    }
                }
            } finally {
                try {
                    keysConnection.rollback();
                } catch (SQLException ignored) {
                    // closing anyway
                }
            }
        }
        return false;
    }

    /** Looks a batch of target keys up on the source; adds the ones it lacks to the samples (at most {@code max}). */
    private int extraIn(
            Connection src,
            List<Object[]> batch,
            List<ColumnMeta> sourceKeys,
            CanonicalType[] sourceTypes,
            List<String> sourceKeyNames,
            ValueBinder sourceBinder,
            long max)
            throws SQLException {
        Dialect source = ctx.sourceDialect();
        String sql = SqlBuilder.select(
                source,
                ctx.sourceSchema(),
                setup.source().name(),
                sourceKeys,
                List.of(sourceTypes),
                SqlBuilder.and(
                        SqlGuard.wrap(task.whereClause()), SqlBuilder.keyIn(source, sourceKeyNames, batch.size())),
                List.of(),
                null);
        List<Object[]> onSource = new ArrayList<>();
        try (PreparedStatement ps = src.prepareStatement(sql)) {
            ps.setQueryTimeout(timeoutSeconds);
            int index = 1;
            for (Object[] row : batch) {
                for (int i = 0; i < row.length; i++) {
                    sourceBinder.bind(ps, index++, row[i], sourceTypes[i], Integer.MIN_VALUE, true);
                }
            }
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Object[] row = ValueReader.readRow(rs, sourceTypes);
                    for (int i = 0; i < row.length; i++) {
                        int k = keys[i];
                        row[i] = values.expected(row[i], types[k], true);
                    }
                    onSource.add(row);
                }
            }
        }
        Set<List<Object>> known = new HashSet<>();
        for (Object[] row : onSource) known.add(keyOfKeys(row));
        int added = 0;
        for (Object[] row : batch) {
            if (added >= max) break;
            if (known.contains(keyOfKeys(row)) || looselyKnown(row, onSource)) continue;
            List<String> parts = new ArrayList<>(keys.length);
            for (int i = 0; i < keys.length; i++) {
                parts.add(names[keys[i]] + "=" + ValueComparator.display(row[i]));
            }
            samples.add(new CompareSample(CompareSample.EXTRA, String.join(", ", parts), List.of()));
            added++;
        }
        return added;
    }

    /** A key of key-only rows (values in key-column order). */
    private List<Object> keyOfKeys(Object[] row) {
        List<Object> key = new ArrayList<>(keys.length);
        for (int i = 0; i < keys.length; i++) key.add(values.key(row[i], types[keys[i]]));
        return key;
    }

    private boolean looselyKnown(Object[] row, List<Object[]> onSource) {
        if ((long) onSource.size() * keys.length > LOOSE_PAIRS) return false;
        for (Object[] candidate : onSource) {
            boolean same = true;
            for (int i = 0; i < keys.length; i++) {
                same &= values.sameKey(candidate[i], row[i], types[keys[i]]);
            }
            if (same) return true;
        }
        return false;
    }
}
