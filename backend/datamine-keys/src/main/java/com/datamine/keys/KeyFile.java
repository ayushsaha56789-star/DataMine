package com.datamine.keys;

import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * The installation's own keys ({@code datamine.keys}): a properties file with a random value for each {@link Secret},
 * made by the first service that needs a secret nobody configured, and read by the others.
 *
 * <p>Services starting together must agree on the values, so the file is only ever made or written again while
 * holding a lock ({@code datamine.keys.lock} next to it), and always as a whole: a new file is renamed over the old
 * one, so a reader never sees half of it. Where the file system has POSIX permissions, only its owner may read it.
 */
final class KeyFile {

    /** Older encryption keys, separated by commas: they still decrypt, never encrypt. */
    static final String OLD_KEYS = "encryption-old-keys";

    static final String HEADER = """
            # DataMine's keys for this installation, made with random values on the first start. Every service reads
            # the ones it needs from here unless DATAMINE_JWT_SECRET, DATAMINE_INTERNAL_KEY or DATAMINE_ENCRYPTION_KEY
            # is set (or the same name with _FILE, naming a file that holds the value).
            #
            # Keep this file private, and back it up with DataMine's data: saved database passwords and webhooks cannot
            # be read without encryption-key. To change that key, move its value to encryption-old-keys (separate
            # several with commas), put a new one in encryption-key (openssl rand -base64 32) and restart DataMine.
            # Saved values move to the new key at start; Settings > System shows when none is left on an older key.
            """;

    /** What {@link #load} did to the file. */
    enum Change {
        NONE,
        MADE,
        COMPLETED
    }

    record Loaded(Map<String, String> entries, Change change) {}

    private final Path path;
    private final SecureRandom random;

    KeyFile(Path path, SecureRandom random) {
        this.path = path.toAbsolutePath().normalize();
        this.random = random;
    }

    Path path() {
        return path;
    }

    /** The file's entries with a value, or none when there is no file. */
    Map<String, String> read() {
        String text;
        try {
            text = Files.readString(path, StandardCharsets.UTF_8);
        } catch (NoSuchFileException e) {
            return Map.of();
        } catch (IOException e) {
            throw new SecretException(
                    "DataMine cannot read its key file " + path + ": " + reason(e) + ".",
                    "Let the user DataMine runs as read it, or set DATAMINE_KEY_FILE to another place.",
                    e);
        }
        Properties properties = new Properties();
        try {
            properties.load(new StringReader(text));
        } catch (IOException | IllegalArgumentException e) {
            throw new SecretException(
                    "DataMine's key file " + path + " cannot be read as name=value lines: " + reason(e) + ".",
                    "Correct the file, or restore it from a backup.",
                    e);
        }
        Map<String, String> entries = new LinkedHashMap<>();
        for (String name : properties.stringPropertyNames()) {
            String value = properties.getProperty(name).trim();
            if (!value.isEmpty()) entries.put(name, value);
        }
        return entries;
    }

    /**
     * The file's entries, after giving each of {@code needed} that has none a new random value. Then every secret
     * DataMine knows gets one, so that the first service to start makes the keys the others will use.
     */
    Loaded load(Collection<Secret> needed) {
        Map<String, String> entries = read();
        if (hasAll(entries, needed)) return new Loaded(entries, Change.NONE);
        synchronized (KeyFile.class) {
            Path lockFile = path.resolveSibling(path.getFileName() + ".lock");
            try {
                Files.createDirectories(path.getParent());
                try (FileChannel channel =
                                FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                        FileLock ignored = channel.lock()) {
                    entries = new LinkedHashMap<>(read());
                    if (hasAll(entries, needed)) return new Loaded(entries, Change.NONE);
                    Change change = Files.exists(path) ? Change.COMPLETED : Change.MADE;
                    for (Secret s : Secret.values()) {
                        entries.computeIfAbsent(s.fileEntry, name -> generate(s));
                    }
                    write(entries);
                    return new Loaded(Map.copyOf(entries), change);
                }
            } catch (IOException e) {
                throw new SecretException(
                        "DataMine cannot write its key file " + path + ": " + reason(e) + ".",
                        "Let the user DataMine runs as write to " + path.getParent() + ", or set DATAMINE_KEY_FILE"
                                + " to a place it may write to. Or set DATAMINE_JWT_SECRET, DATAMINE_INTERNAL_KEY and"
                                + " DATAMINE_ENCRYPTION_KEY, so that no key file is needed.",
                        e);
            }
        }
    }

    /** True when other users of this computer may read the file (only known where there are POSIX permissions). */
    boolean readableByOthers() {
        try {
            Set<PosixFilePermission> permissions = Files.getPosixFilePermissions(path);
            return permissions.contains(PosixFilePermission.GROUP_READ)
                    || permissions.contains(PosixFilePermission.OTHERS_READ);
        } catch (UnsupportedOperationException | IOException e) {
            return false;
        }
    }

    private String generate(Secret secret) {
        byte[] bytes = new byte[secret.generatedBytes];
        random.nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private void write(Map<String, String> entries) throws IOException {
        StringBuilder text = new StringBuilder(HEADER);
        for (Secret s : Secret.values()) {
            line(text, s.fileEntry, entries.get(s.fileEntry));
        }
        entries.forEach((name, value) -> {
            if (Secret.byEntry(name) == null) line(text, name, value);
        });
        // A temporary file is made readable by its owner only where the file system has POSIX permissions.
        Path temporary = Files.createTempFile(path.getParent(), "." + path.getFileName() + "-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.write(ByteBuffer.wrap(text.toString().getBytes(StandardCharsets.UTF_8)));
                channel.force(true);
            }
            try {
                Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void line(StringBuilder text, String name, String value) {
        text.append(escape(name, true)).append('=').append(escape(value, false)).append('\n');
    }

    /** As {@link Properties#load} reads it back; base64 values need none of it. */
    static String escape(String s, boolean name) {
        StringBuilder out = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\f' -> out.append("\\f");
                case '=', ':', ' ', '#', '!' -> {
                    if (name) out.append('\\');
                    out.append(c);
                }
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static boolean hasAll(Map<String, String> entries, Collection<Secret> needed) {
        for (Secret s : needed) {
            if (!entries.containsKey(s.fileEntry)) return false;
        }
        return true;
    }

    private static String reason(Exception e) {
        String message = e.getMessage();
        String name = e.getClass().getSimpleName();
        if (e instanceof java.nio.file.AccessDeniedException) return "permission denied (" + message + ")";
        return message == null ? name : name + ": " + message;
    }
}
