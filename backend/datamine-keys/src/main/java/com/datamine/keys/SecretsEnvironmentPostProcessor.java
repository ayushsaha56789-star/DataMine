package com.datamine.keys;

import org.apache.commons.logging.Log;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the secrets a DataMine application uses before anything reads them, refuses values that must not be used,
 * and publishes the results as the properties the application reads ({@link Secret#property}). For each secret the
 * application lists in {@value #NEEDED}, the first of these wins:
 *
 * <ol>
 *   <li>its Spring property, or its environment variable ({@code DATAMINE_JWT_SECRET} and so on);
 *   <li>the file named by the variable with {@code _FILE} added (Docker and Kubernetes secrets);
 *   <li>the installation's key file ({@code DATAMINE_KEY_FILE}, by default {@code datamine.keys} in
 *       {@code DATAMINE_DATA_DIR}), made with random values when it does not exist yet.
 * </ol>
 *
 * <p>Older encryption keys decrypt values saved before the key changed; the services then move those values to the
 * current key. They come from {@code DATAMINE_ENCRYPTION_OLD_KEYS} (or its {@code _FILE}), from the key file's
 * {@code encryption-old-keys}, and from the key file's {@code encryption-key} when another key is set.
 */
public class SecretsEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    /** The secrets an application uses, by their key-file names: jwt-secret, internal-key, encryption-key. */
    public static final String NEEDED = "datamine.keys.needed";

    /** The older encryption keys, as published (a list). */
    public static final String OLD_KEYS = "datamine.encryption.old-keys";

    static final String OLD_KEYS_VARIABLE = "DATAMINE_ENCRYPTION_OLD_KEYS";
    static final String KEY_FILE_VARIABLE = "DATAMINE_KEY_FILE";
    static final String DATA_DIR_VARIABLE = "DATAMINE_DATA_DIR";
    static final String DEFAULT_DATA_DIR = "./.runtime/data";
    static final String KEY_FILE_NAME = "datamine.keys";
    static final String PROPERTY_SOURCE = "datamineKeys";

    /** After the configuration files are read (ConfigDataEnvironmentPostProcessor), before anything binds them. */
    public static final int ORDER = Ordered.LOWEST_PRECEDENCE - 100;

    private static final SecureRandom RANDOM = new SecureRandom();

    private record Found(String value, String origin) {}

    private final Log log;

    public SecretsEnvironmentPostProcessor(DeferredLogFactory logFactory) {
        this.log = logFactory.getLog(SecretsEnvironmentPostProcessor.class);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Set<Secret> needed = needed(environment);
        if (needed.isEmpty()) return;

        Map<Secret, Found> found = new EnumMap<>(Secret.class);
        Set<Secret> missing = EnumSet.noneOf(Secret.class);
        for (Secret s : needed) {
            Found f = configured(environment, s);
            if (f == null) {
                missing.add(s);
            } else {
                s.check(f.value(), f.origin());
                found.put(s, f);
            }
        }

        KeyFile keyFile = new KeyFile(keyFilePath(environment), RANDOM);
        Map<String, String> fileEntries = null;
        if (!missing.isEmpty()) {
            KeyFile.Loaded loaded = keyFile.load(missing);
            fileEntries = loaded.entries();
            switch (loaded.change()) {
                case MADE ->
                    log.info("Made the key file " + keyFile.path() + " with random keys for this installation. Keep"
                            + " it private and back it up with DataMine's data: saved passwords cannot be read"
                            + " without it.");
                case COMPLETED -> log.info("Added random keys to the key file " + keyFile.path());
                case NONE -> {}
            }
            if (keyFile.readableByOthers()) {
                log.warn("Other users of this computer may read the key file " + keyFile.path() + ". Allow only its"
                        + " owner: chmod 600 " + keyFile.path());
            }
            for (Secret s : missing) {
                Found f = new Found(fileEntries.get(s.fileEntry), "the key file " + keyFile.path());
                s.check(f.value(), f.origin());
                found.put(s, f);
            }
        }

        Map<String, Object> published = new LinkedHashMap<>();
        found.forEach((s, f) -> published.put(s.property, f.value()));
        List<String> oldKeys = List.of();
        if (found.containsKey(Secret.ENCRYPTION_KEY)) {
            oldKeys = oldKeys(
                    environment,
                    keyFile,
                    fileEntries,
                    found.get(Secret.ENCRYPTION_KEY).value());
            for (int i = 0; i < oldKeys.size(); i++) {
                published.put(OLD_KEYS + "[" + i + "]", oldKeys.get(i));
            }
        }
        environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE, published));
        log.info(summary(found, oldKeys.size()));
    }

    /** The secrets listed in {@value #NEEDED}. */
    static Set<Secret> needed(ConfigurableEnvironment environment) {
        List<String> names = Binder.get(environment)
                .bind(NEEDED, Bindable.listOf(String.class))
                .orElse(List.of());
        Set<Secret> needed = EnumSet.noneOf(Secret.class);
        for (String name : names) {
            if (name == null || name.isBlank()) continue;
            Secret s = Secret.byEntry(name.trim());
            if (s == null) {
                throw new IllegalStateException(NEEDED + " lists '" + name.trim() + "': it knows jwt-secret,"
                        + " internal-key and encryption-key");
            }
            needed.add(s);
        }
        return needed;
    }

    static Path keyFilePath(ConfigurableEnvironment environment) {
        String file = environment.getProperty(KEY_FILE_VARIABLE);
        String dir = environment.getProperty(DATA_DIR_VARIABLE);
        try {
            if (hasText(file)) return Path.of(file.trim());
            return Path.of(hasText(dir) ? dir.trim() : DEFAULT_DATA_DIR, KEY_FILE_NAME);
        } catch (InvalidPathException e) {
            throw new SecretException(
                    "The key file's place is not a valid path: " + e.getMessage() + ".",
                    "Correct " + (hasText(file) ? KEY_FILE_VARIABLE : DATA_DIR_VARIABLE) + ".",
                    e);
        }
    }

    /** The value set for the secret, from its property, its variable or the file its {@code _FILE} variable names. */
    private static Found configured(ConfigurableEnvironment environment, Secret s) {
        String value = environment.getProperty(s.property);
        if (hasText(value)) return new Found(value.trim(), s.property);
        value = environment.getProperty(s.variable);
        if (hasText(value)) return new Found(value.trim(), s.variable);
        String fileVariable = s.variable + "_FILE";
        String file = environment.getProperty(fileVariable);
        if (hasText(file)) return new Found(readFile(fileVariable, file), file.trim() + " (" + fileVariable + ")");
        return null;
    }

    private List<String> oldKeys(
            ConfigurableEnvironment environment, KeyFile keyFile, Map<String, String> fileEntries, String current) {
        Set<String> keys = new LinkedHashSet<>();
        Binder.get(environment)
                .bind(OLD_KEYS, Bindable.listOf(String.class))
                .ifBound(list -> list.forEach(k -> addKeys(keys, k)));
        addKeys(keys, environment.getProperty(OLD_KEYS_VARIABLE));
        String file = environment.getProperty(OLD_KEYS_VARIABLE + "_FILE");
        if (hasText(file)) addKeys(keys, readFile(OLD_KEYS_VARIABLE + "_FILE", file));
        // The key file is only read here, never made: older keys are an addition, not a need.
        Map<String, String> entries = fileEntries != null ? fileEntries : keyFile.read();
        addKeys(keys, entries.get(KeyFile.OLD_KEYS));
        addKeys(keys, entries.get(Secret.ENCRYPTION_KEY.fileEntry));
        keys.remove(current);
        return List.copyOf(keys);
    }

    /** Adds the keys in a list separated by commas or line breaks. */
    private static void addKeys(Set<String> keys, String list) {
        if (list == null) return;
        for (String key : list.split("[,\\r\\n]")) {
            if (!key.isBlank()) keys.add(key.trim());
        }
    }

    private static String readFile(String variable, String file) {
        try {
            return Files.readString(Path.of(file.trim()), StandardCharsets.UTF_8)
                    .trim();
        } catch (IOException | InvalidPathException e) {
            throw new SecretException(
                    variable + " names the file " + file.trim() + ", which DataMine cannot read: " + e + ".",
                    "Correct the path, let the user DataMine runs as read the file, or unset " + variable + ".",
                    e);
        }
    }

    /** "Secrets: jwt-secret from DATAMINE_JWT_SECRET; internal-key and encryption-key from the key file ...". */
    private static String summary(Map<Secret, Found> found, int oldKeys) {
        Map<String, List<String>> byOrigin = new LinkedHashMap<>();
        found.forEach((s, f) ->
                byOrigin.computeIfAbsent(f.origin(), o -> new ArrayList<>()).add(s.fileEntry));
        List<String> parts = new ArrayList<>();
        byOrigin.forEach((origin, names) -> parts.add(list(names) + " from " + origin));
        String text = "Secrets: " + String.join("; ", parts);
        if (oldKeys > 0) text += "; " + oldKeys + " older encryption key" + (oldKeys == 1 ? "" : "s");
        return text;
    }

    /** "a", "a and b", "a, b and c". */
    private static String list(List<String> names) {
        if (names.size() == 1) return names.get(0);
        return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
    }

    private static boolean hasText(String s) {
        return s != null && !s.isBlank();
    }
}
