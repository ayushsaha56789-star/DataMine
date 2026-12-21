package com.datamine.common.retention;

import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.time.temporal.TemporalAccessor;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.zip.GZIPOutputStream;

/**
 * The rows one clean-up removes for one rule, as JSON lines in a gzip file: {@code {"table":"…","row":{…}}} per
 * row, columns in lower case, times as ISO-8601 instants, binary values in Base64. The file is made at the first
 * row (a clean-up that removes nothing leaves none) and readable by its owner only.
 */
final class Archive implements Closeable {

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private Path file;
    private OutputStream out;
    private long rows;

    Archive(Path file) {
        this.file = file;
    }

    Path file() {
        return file;
    }

    long rows() {
        return rows;
    }

    void write(String table, Map<String, Object> row) {
        try {
            if (out == null) out = open();
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("table", table.toLowerCase(Locale.ROOT));
            line.put("row", row);
            out.write(JSON.writeValueAsBytes(line));
            out.write('\n');
            rows++;
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write the archive " + file + ": " + e.getMessage(), e);
        }
    }

    /** Everything written so far is in the file (still compressed, but complete up to here). */
    void flush() {
        if (out == null) return;
        try {
            out.flush();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write the archive " + file + ": " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        if (out == null) return;
        try {
            out.close();
        } catch (IOException e) {
            throw new UncheckedIOException("Could not write the archive " + file + ": " + e.getMessage(), e);
        } finally {
            out = null;
        }
    }

    private OutputStream open() throws IOException {
        // the archive's folder and the service's folder in it: the owner's only, when this makes them
        Path dir = file.getParent();
        for (Path folder : new Path[] {dir.getParent(), dir}) {
            if (folder != null && !Files.isDirectory(folder)) {
                Files.createDirectories(folder);
                ownerOnly(folder, "rwx------");
            }
        }
        // two clean-ups in the same second: the second one's file gets "-2", and so on
        String name = file.getFileName().toString();
        String base = name.substring(0, name.length() - ".jsonl.gz".length());
        OutputStream raw = null;
        for (int n = 1; raw == null; n++) {
            Path candidate = n == 1 ? file : dir.resolve(base + "-" + n + ".jsonl.gz");
            try {
                raw = Files.newOutputStream(candidate, StandardOpenOption.CREATE_NEW);
                file = candidate;
            } catch (FileAlreadyExistsException e) {
                if (n >= 100) throw e;
            }
        }
        ownerOnly(file, "rw-------");
        return new GZIPOutputStream(raw, 64 * 1024, true);
    }

    private static void ownerOnly(Path path, String permissions) throws IOException {
        if (path.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        }
    }

    /** A column's value as JSON can hold it. */
    static Object value(Object v) throws SQLException {
        if (v == null || v instanceof Number || v instanceof Boolean || v instanceof String) return v;
        if (v instanceof Timestamp t) return t.toInstant().toString();
        if (v instanceof OffsetDateTime o) return o.toInstant().toString();
        if (v instanceof ZonedDateTime z) return z.toInstant().toString();
        if (v instanceof TemporalAccessor) return v.toString();
        if (v instanceof java.util.Date d) return d.toInstant().toString();
        if (v instanceof Clob c) return c.getSubString(1, (int) c.length());
        if (v instanceof byte[] b) return Base64.getEncoder().encodeToString(b);
        if (v instanceof Blob b) return Base64.getEncoder().encodeToString(b.getBytes(1, (int) b.length()));
        return v.toString();
    }
}
