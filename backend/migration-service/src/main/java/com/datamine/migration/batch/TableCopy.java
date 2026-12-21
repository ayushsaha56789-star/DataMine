package com.datamine.migration.batch;

import com.datamine.dialect.Dialect;
import com.datamine.dialect.data.SqlBuilder;
import com.datamine.dialect.data.ValueBinder;
import com.datamine.dialect.data.ValueReader;
import com.datamine.dialect.jdbc.ConnectionTester;
import com.datamine.dialect.metadata.MetadataReader;
import com.datamine.dialect.model.ColumnMeta;
import com.datamine.dialect.model.TableMeta;
import com.datamine.dialect.transform.RowTransformer;
import com.datamine.dialect.types.CanonicalType;
import com.datamine.migration.config.MigrationProperties;
import com.datamine.migration.domain.LoadMode;
import com.datamine.migration.domain.TableStatus;
import com.datamine.migration.domain.TableTask;
import com.datamine.migration.repository.TableTaskRepository;
import com.datamine.migration.service.Credentials;
import com.datamine.migration.service.JdbcSessions;
import com.datamine.migration.service.MigrationLogger;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ExitStatus;
import org.springframework.batch.core.listener.SkipListener;
import org.springframework.batch.core.listener.StepExecutionListener;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ExecutionContext;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.ItemStreamException;
import org.springframework.batch.infrastructure.item.ItemStreamReader;
import org.springframework.batch.infrastructure.item.ItemStreamWriter;

import java.nio.ByteBuffer;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Copies one table: a reader streaming source rows in primary-key order, a processor running the column
 * transforms, and a writer inserting chunks in JDBC batches (committed per chunk). Counters are saved in the step's
 * execution context at every commit, so a restart continues after the rows already written.
 *
 * <p>With the load mode UPSERT the writer updates the target rows that have the same primary key and inserts the
 * others: a batch of UPDATEs first, then a batch of INSERTs for the rows no UPDATE found. The same statements work
 * on every engine (no MERGE, whose large-object and type handling differs per engine). An incremental copy reads
 * only the rows of its window (see {@link Window}) and saves the window's end as the next start once the table
 * completes.
 */
final class TableCopy implements StepExecutionListener {

    static final String READ = "datamine.read";
    static final String WRITTEN = "datamine.written";
    static final String SKIPPED = "datamine.skipped";
    static final String UPDATED = "datamine.updated";
    private static final long PROGRESS_INTERVAL_MS = 500;

    private final RunContext ctx;
    private final TaskSnapshot task;
    private final JdbcSessions sessions;
    private final TableTaskRepository tables;
    private final MigrationLogger logger;
    private final MigrationProperties properties;
    private final Clock clock;
    /** Rows written to the targets, for Prometheus: rate() of it is rows a second. */
    private final Counter copied;

    private final AtomicLong read = new AtomicLong();
    private final AtomicLong written = new AtomicLong();
    private final AtomicLong skipped = new AtomicLong();
    private final AtomicLong updated = new AtomicLong();
    private final AtomicInteger loggedSkips = new AtomicInteger();
    private volatile long lastSaved;
    private volatile TableSetup setup;
    private volatile Instant started;
    private volatile long writtenAtStart;

    TableCopy(
            RunContext ctx,
            TaskSnapshot task,
            JdbcSessions sessions,
            TableTaskRepository tables,
            MigrationLogger logger,
            MigrationProperties properties,
            Clock clock,
            MeterRegistry meters) {
        this.ctx = ctx;
        this.task = task;
        this.sessions = sessions;
        this.tables = tables;
        this.logger = logger;
        this.properties = properties;
        this.clock = clock;
        this.copied = Counter.builder("datamine.rows.copied")
                .description("Rows written to target databases (inserted or updated), by source and target engine")
                .tag("source", Credentials.type(ctx.source()).name().toLowerCase(Locale.ROOT))
                .tag("target", Credentials.type(ctx.target()).name().toLowerCase(Locale.ROOT))
                .register(meters);
    }

    private boolean upserting() {
        return ctx.options().getLoadMode() == LoadMode.UPSERT;
    }

    Reader reader() {
        return new Reader();
    }

    ItemProcessor<Object[], Object[]> processor() {
        return row -> setup().transformer().apply(row);
    }

    Writer writer() {
        return new Writer();
    }

    SkipListener<Object[], Object[]> skipListener() {
        return new Skips();
    }

    /** Reads the source metadata once, whichever needs it first. */
    synchronized TableSetup setup() {
        if (setup == null) {
            try (Connection c = sessions.open(ctx.source(), true, true, 0)) {
                setup = TableSetup.load(c, ctx, task, tables.findById(task.id()).orElse(null));
            } catch (SQLException e) {
                throw new ItemStreamException("Cannot read the source table: " + ConnectionTester.describe(e), e);
            }
        }
        return setup;
    }

    // ------------------------------------------------------------------ step listener

    @Override
    public void beforeStep(StepExecution stepExecution) {
        started = clock.instant();
        tables.started(task.id(), started);
        TableSetup s = setup();
        logger.info(
                ctx.migrationId(),
                task.sourceTable(),
                "Copying " + ctx.sourceSchema() + "." + task.sourceTable() + " → " + ctx.targetSchema() + "."
                        + task.targetTable()
                        + (s.transformer().isPassthrough() ? "" : " with column settings")
                        + (upserting() ? ", inserting new rows and updating existing ones" : "")
                        + (s.ordered() ? "" : " (no primary key: rows are read in the database's own order)"));
    }

    @Override
    public ExitStatus afterStep(StepExecution stepExecution) {
        saveProgress(true);
        Instant now = clock.instant();
        BatchStatus batch = stepExecution.getStatus();
        TableStatus status = switch (batch) {
            case COMPLETED -> TableStatus.COMPLETED;
            case STOPPED, STOPPING -> TableStatus.STOPPED;
            default -> TableStatus.FAILED;
        };
        String error = status == TableStatus.FAILED ? firstError(stepExecution.getFailureExceptions()) : null;
        tables.finished(task.id(), status, now, error);

        long rows = written.get();
        double seconds = started == null
                ? 0
                : Math.max(0.001, Duration.between(started, now).toMillis() / 1000.0);
        String skippedText = skipped.get() == 0 ? "" : ", " + skipped.get() + " rows skipped";
        String split = upserting() ? " (" + updated.get() + " updated, " + (rows - updated.get()) + " inserted)" : "";
        switch (status) {
            case COMPLETED -> {
                logger.info(
                        ctx.migrationId(),
                        task.sourceTable(),
                        String.format(
                                Locale.ROOT,
                                "Done: %d rows written%s in %.1f s (%.0f rows/s)%s",
                                rows,
                                split,
                                seconds,
                                (rows - writtenAtStart) / seconds,
                                skippedText));
                advanceMark();
            }
            case STOPPED ->
                logger.warn(
                        ctx.migrationId(),
                        task.sourceTable(),
                        "Stopped after " + rows + " rows" + skippedText + ". Restart continues from here.");
            default ->
                logger.error(
                        ctx.migrationId(),
                        task.sourceTable(),
                        "Failed after " + rows + " rows" + skippedText + ": " + error);
        }
        return null;
    }

    /** The window was copied: the next incremental copy starts at its end. */
    private void advanceMark() {
        TableSetup s = setup;
        Window window = s == null ? null : s.window();
        if (window == null) return;
        String next = window.next();
        if (next != null && !Objects.equals(next, window.from())) tables.marked(task.id(), next);
        if (next == null) return;
        logger.info(
                ctx.migrationId(),
                task.sourceTable(),
                "The next incremental copy reads rows with " + window.column()
                        + (window.inclusiveFrom() ? " ≥ " : " > ")
                        + next
                        + (skipped.get() == 0
                                ? ""
                                : "; the " + skipped.get() + " skipped rows are read again only if their "
                                        + window.column() + " changes"));
    }

    private static String firstError(List<Throwable> failures) {
        if (failures == null || failures.isEmpty()) return "The table copy did not finish";
        String message = ConnectionTester.describe(failures.getFirst());
        return message.length() > 1900 ? message.substring(0, 1900) + "…" : message;
    }

    private void saveProgress(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastSaved < PROGRESS_INTERVAL_MS) return;
        lastSaved = now;
        tables.progress(task.id(), read.get(), written.get(), skipped.get(), updated.get());
    }

    /**
     * Rows a chunk is committed to the target first and its position to the service database second. If an attempt
     * was cut off in between (a crash), the target holds rows the saved position does not know about. Rows are
     * written in source order by a single writer, so those are exactly the next rows of the source.
     *
     * @return rows on the target beyond {@code targetCountBefore + written} (negative: fewer than expected)
     */
    private long rowsAheadOnTarget(long written) throws SQLException {
        long before =
                tables.findById(task.id()).map(TableTask::getTargetCountBefore).orElse(0L);
        Dialect target = ctx.targetDialect();
        try (Connection c = sessions.open(ctx.target(), true, true, 0)) {
            String name = new MetadataReader(c)
                    .table(ctx.targetSchema(), task.targetTable())
                    .map(TableMeta::name)
                    .orElse(task.targetTable());
            try (Statement st = c.createStatement();
                    ResultSet rs = st.executeQuery(SqlBuilder.count(target, ctx.targetSchema(), name, null))) {
                long actual = rs.next() ? rs.getLong(1) : 0;
                return actual - before - written;
            }
        }
    }

    // ------------------------------------------------------------------ reader

    final class Reader implements ItemStreamReader<Object[]> {

        private Connection connection;
        private Statement statement;
        private ResultSet rows;
        private CanonicalType[] types;
        private boolean exhausted;

        @Override
        public void open(ExecutionContext context) {
            TableSetup s = setup();
            try {
                connection = sessions.open(ctx.source(), true, false, 0);
                if (s.window() == null) {
                    statement = connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                    statement.setFetchSize(ctx.options().getFetchSize());
                    rows = statement.executeQuery(s.selectSql());
                } else {
                    // a prepared statement only here: a filter using "?" as an operator (PostgreSQL JSON) still
                    // works in full copies
                    PreparedStatement ps = connection.prepareStatement(
                            s.selectSql(), ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
                    statement = ps;
                    ps.setFetchSize(ctx.options().getFetchSize());
                    s.window().bind(ps, 1, ctx.sourceDialect());
                    rows = ps.executeQuery();
                }
                types = s.readTypes().toArray(CanonicalType[]::new);
                long resumeAfter = context.getLong(READ, 0L);
                long alreadyWritten = context.getLong(WRITTEN, 0L);
                // rows written again after an interruption are updates, so with UPSERT there is nothing to correct
                if (ctx.attempt() > 1 && !upserting()) {
                    long ahead = rowsAheadOnTarget(alreadyWritten);
                    if (ahead > 0) {
                        resumeAfter += ahead;
                        alreadyWritten += ahead;
                        logger.warn(
                                ctx.migrationId(),
                                task.sourceTable(),
                                "The target already has " + ahead + " rows after the last saved position (the previous"
                                        + " attempt was interrupted while saving); continuing after them");
                    } else if (ahead < 0) {
                        logger.warn(
                                ctx.migrationId(),
                                task.sourceTable(),
                                "The target has " + (-ahead) + " fewer rows than this migration wrote (deleted on the"
                                        + " target?); the row-count check will show it");
                    }
                }
                long passed = 0;
                while (passed < resumeAfter && rows.next()) passed++;
                if (passed < resumeAfter) exhausted = true;
                read.set(resumeAfter);
                written.set(alreadyWritten);
                skipped.set(context.getLong(SKIPPED, 0L));
                updated.set(context.getLong(UPDATED, 0L));
                writtenAtStart = written.get();
                if (resumeAfter > 0) {
                    logger.info(
                            ctx.migrationId(),
                            task.sourceTable(),
                            "Resuming after " + resumeAfter + " rows already copied"
                                    + (s.ordered() ? "" : " (no primary key: assumes the source rows did not change)"));
                }
            } catch (SQLException e) {
                close();
                throw new ItemStreamException(
                        "Cannot read " + task.sourceTable() + ": " + ConnectionTester.describe(e), e);
            }
        }

        @Override
        public Object[] read() throws SQLException {
            if (exhausted || !rows.next()) {
                exhausted = true;
                return null;
            }
            read.incrementAndGet();
            return ValueReader.readRow(rows, types);
        }

        @Override
        public void update(ExecutionContext context) {
            context.putLong(READ, read.get());
            context.putLong(WRITTEN, written.get());
            context.putLong(SKIPPED, skipped.get());
            context.putLong(UPDATED, updated.get());
        }

        @Override
        public void close() {
            closeQuietly(rows);
            closeQuietly(statement);
            if (connection != null) {
                try {
                    connection.rollback(); // nothing was changed; ends the read-only transaction
                } catch (SQLException ignored) {
                    // closing anyway
                }
                closeQuietly(connection);
            }
            rows = null;
            statement = null;
            connection = null;
        }
    }

    // ------------------------------------------------------------------ writer

    final class Writer implements ItemStreamWriter<Object[]> {

        private Connection connection;
        private PreparedStatement insert;
        private CanonicalType[] types;
        private boolean[] notNull;
        private ValueBinder binder;
        private String identityOff;

        // UPSERT only
        private int[] keyPositions;
        private int[] setPositions;
        private PreparedStatement update;
        private String existsSql;
        private PreparedStatement exists;

        @Override
        public void open(ExecutionContext context) {
            TableSetup s = setup();
            Dialect target = ctx.targetDialect();
            try {
                connection = sessions.open(ctx.target(), false, false, 0);
                TableMeta table = new MetadataReader(connection)
                        .table(ctx.targetSchema(), task.targetTable())
                        .orElseThrow(() -> new ItemStreamException(
                                "Target table " + ctx.targetSchema() + "." + task.targetTable() + " does not exist"));
                List<RowTransformer.OutputColumn> outputs = s.transformer().outputColumns();
                List<String> names = new ArrayList<>();
                List<String> missing = new ArrayList<>();
                types = new CanonicalType[outputs.size()];
                notNull = new boolean[outputs.size()];
                boolean[] generated = new boolean[outputs.size()];
                boolean identity = false;
                for (int i = 0; i < outputs.size(); i++) {
                    ColumnMeta column = table.column(outputs.get(i).name()).orElse(null);
                    if (column == null) {
                        missing.add(outputs.get(i).name());
                        continue;
                    }
                    names.add(column.name());
                    types[i] = target.toCanonical(column);
                    notNull[i] = !column.nullable();
                    generated[i] = column.autoIncrement();
                    identity |= column.autoIncrement();
                }
                if (!missing.isEmpty()) {
                    throw new ItemStreamException(
                            "Target table " + table.name() + " has no column " + String.join(", ", missing));
                }
                insert =
                        connection.prepareStatement(SqlBuilder.insert(target, ctx.targetSchema(), table.name(), names));
                if (upserting()) prepareUpsert(table, names, generated);
                binder = new ValueBinder(target);
                String qualified = target.qualify(ctx.targetSchema(), table.name());
                String identityOn = identity ? target.identityInsert(qualified, true) : null;
                if (identityOn != null) {
                    try (Statement st = connection.createStatement()) {
                        st.execute(identityOn);
                    }
                    identityOff = target.identityInsert(qualified, false);
                }
                connection.commit();
            } catch (SQLException e) {
                close();
                throw new ItemStreamException(
                        "Cannot write to " + task.targetTable() + ": " + ConnectionTester.describe(e), e);
            } catch (RuntimeException e) {
                close();
                throw e;
            }
        }

        /**
         * Finds the target's primary key among the written columns; the other columns (except generated ones) are
         * the ones an update sets.
         */
        private void prepareUpsert(TableMeta table, List<String> names, boolean[] generated) throws SQLException {
            List<String> key =
                    table.primaryKey() == null ? List.of() : table.primaryKey().columns();
            if (key.isEmpty()) {
                throw new ItemStreamException("Insert or update needs a primary key on the target table " + table.name()
                        + " to find existing rows, and it has none. Add one, or use another load mode.");
            }
            keyPositions = new int[key.size()];
            List<String> absent = new ArrayList<>();
            for (int k = 0; k < key.size(); k++) {
                keyPositions[k] = -1;
                for (int i = 0; i < names.size(); i++) {
                    if (names.get(i).equalsIgnoreCase(key.get(k))) keyPositions[k] = i;
                }
                if (keyPositions[k] < 0) absent.add(key.get(k));
            }
            if (!absent.isEmpty()) {
                throw new ItemStreamException("Insert or update finds rows by the primary key of " + table.name()
                        + ", but " + String.join(", ", absent) + " is not among the copied columns");
            }
            List<String> keyNames = new ArrayList<>();
            for (int position : keyPositions) keyNames.add(names.get(position));
            List<String> setNames = new ArrayList<>();
            List<Integer> set = new ArrayList<>();
            for (int i = 0; i < names.size(); i++) {
                int position = i;
                boolean isKey = Arrays.stream(keyPositions).anyMatch(k -> k == position);
                if (!isKey && !generated[i]) {
                    set.add(i);
                    setNames.add(names.get(i));
                }
            }
            setPositions = set.stream().mapToInt(Integer::intValue).toArray();
            Dialect target = ctx.targetDialect();
            if (!setNames.isEmpty()) {
                update = connection.prepareStatement(
                        SqlBuilder.update(target, ctx.targetSchema(), table.name(), setNames, keyNames));
            }
            existsSql = SqlBuilder.exists(target, ctx.targetSchema(), table.name(), keyNames);
        }

        @Override
        public void write(Chunk<? extends Object[]> chunk) {
            int inserted;
            try {
                inserted = upserting() ? upsert(chunk.getItems()) : insert(chunk.getItems());
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    insert.clearBatch();
                    if (update != null) update.clearBatch();
                    connection.rollback();
                } catch (SQLException ignored) {
                    // the original error is what matters
                }
                String where = chunk.size() == 1
                        ? setup().describeOutputRow(chunk.getItems().getFirst())
                        : chunk.size() + " rows";
                throw new RowWriteException(where + ": " + ConnectionTester.describe(e), e);
            }
            written.addAndGet(chunk.size());
            updated.addAndGet(chunk.size() - inserted);
            copied.increment(chunk.size());
            saveProgress(false);
        }

        /** @return rows inserted */
        private int insert(List<? extends Object[]> rows) throws SQLException {
            for (Object[] row : rows) {
                bindAll(insert, row);
                insert.addBatch();
            }
            if (!rows.isEmpty()) insert.executeBatch();
            return rows.size();
        }

        /**
         * Updates the rows whose key is on the target, then inserts the others. A key repeated within the chunk
         * is inserted once, with its last row (the earlier ones count as updates of it).
         *
         * @return rows inserted
         */
        private int upsert(List<? extends Object[]> rows) throws SQLException {
            boolean[] found = new boolean[rows.size()];
            if (update != null) {
                for (Object[] row : rows) {
                    int index = 1;
                    for (int position : setPositions) index = bind(update, index, row, position);
                    for (int position : keyPositions) index = bind(update, index, row, position);
                    update.addBatch();
                }
                int[] counts = update.executeBatch();
                for (int i = 0; i < rows.size(); i++) {
                    int count = i < counts.length ? counts[i] : Statement.SUCCESS_NO_INFO;
                    // some drivers do not report per-row counts for batches: ask
                    found[i] = count > 0 || (count == Statement.SUCCESS_NO_INFO && exists(rows.get(i)));
                }
            } else {
                for (int i = 0; i < rows.size(); i++) found[i] = exists(rows.get(i));
            }
            Map<List<Object>, Object[]> fresh = new LinkedHashMap<>();
            for (int i = 0; i < rows.size(); i++) {
                if (!found[i]) fresh.put(key(rows.get(i)), rows.get(i));
            }
            return insert(new ArrayList<>(fresh.values()));
        }

        private boolean exists(Object[] row) throws SQLException {
            if (exists == null) exists = connection.prepareStatement(existsSql);
            int index = 1;
            for (int position : keyPositions) index = bind(exists, index, row, position);
            try (ResultSet rs = exists.executeQuery()) {
                return rs.next();
            }
        }

        private List<Object> key(Object[] row) {
            List<Object> key = new ArrayList<>(keyPositions.length);
            for (int position : keyPositions) {
                Object value = row[position];
                key.add(value instanceof byte[] bytes ? ByteBuffer.wrap(bytes) : value);
            }
            return key;
        }

        private void bindAll(PreparedStatement ps, Object[] row) throws SQLException {
            for (int i = 0; i < row.length; i++) bind(ps, i + 1, row, i);
        }

        private int bind(PreparedStatement ps, int index, Object[] row, int position) throws SQLException {
            binder.bind(ps, index, row[position], types[position], Integer.MIN_VALUE, notNull[position]);
            return index + 1;
        }

        @Override
        public void close() {
            if (identityOff != null && connection != null) {
                try (Statement st = connection.createStatement()) {
                    st.execute(identityOff);
                    connection.commit();
                } catch (SQLException ignored) {
                    // the session ends anyway
                }
            }
            closeQuietly(insert);
            closeQuietly(update);
            closeQuietly(exists);
            closeQuietly(connection);
            insert = null;
            update = null;
            exists = null;
            connection = null;
            identityOff = null;
        }
    }

    // ------------------------------------------------------------------ skipped rows

    final class Skips implements SkipListener<Object[], Object[]> {

        @Override
        public void onSkipInRead(Throwable t) {
            skipped(null, t);
        }

        @Override
        public void onSkipInProcess(Object[] item, Throwable t) {
            skipped(setup().describeSourceRow(item), t);
        }

        @Override
        public void onSkipInWrite(Object[] item, Throwable t) {
            skipped(null, t); // the writer's message already names the row
        }

        private void skipped(String row, Throwable t) {
            skipped.incrementAndGet();
            int n = loggedSkips.incrementAndGet();
            int max = properties.loggedSkipsPerTable();
            if (n <= max) {
                String reason = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
                logger.warn(
                        ctx.migrationId(), task.sourceTable(), "Skipped " + (row == null ? "" : row + ": ") + reason);
            } else if (n == max + 1) {
                logger.warn(
                        ctx.migrationId(),
                        task.sourceTable(),
                        "More rows were skipped; they are counted but no longer logged one by one");
            }
        }
    }

    private static void closeQuietly(AutoCloseable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Exception ignored) {
            // nothing more to do
        }
    }
}
