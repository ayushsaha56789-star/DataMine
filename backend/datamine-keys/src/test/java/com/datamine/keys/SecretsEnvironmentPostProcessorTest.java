package com.datamine.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.diagnostics.FailureAnalysis;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.env.MockEnvironment;

import java.io.IOException;
import java.io.StringReader;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

@ExtendWith(OutputCaptureExtension.class)
class SecretsEnvironmentPostProcessorTest {

    private static final String ALL = "jwt-secret, internal-key, encryption-key";

    private final SecretsEnvironmentPostProcessor processor = new SecretsEnvironmentPostProcessor(Supplier::get);

    @TempDir
    Path dir;

    @Test
    void anApplicationThatNeedsNoSecretIsLeftAlone() {
        MockEnvironment env = env(dir);
        processor.postProcessEnvironment(env, null);
        assertThat(env.getPropertySources().contains(SecretsEnvironmentPostProcessor.PROPERTY_SOURCE))
                .isFalse();
        assertThat(dir.resolve("datamine.keys")).doesNotExist();
    }

    @Test
    void withNothingSetTheFirstServiceMakesAPrivateKeyFileThatTheOthersShare() throws IOException {
        MockEnvironment auth = env(dir, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret, internal-key");
        processor.postProcessEnvironment(auth, null);

        Path file = dir.resolve("datamine.keys");
        assertThat(file).exists();
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            assertThat(Files.getPosixFilePermissions(file))
                    .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        }
        String text = Files.readString(file);
        assertThat(text).startsWith(KeyFile.HEADER);
        Properties entries = new Properties();
        entries.load(new StringReader(text));
        assertThat(entries.stringPropertyNames())
                .containsExactlyInAnyOrder("jwt-secret", "internal-key", "encryption-key");
        assertThat(Base64.getDecoder().decode(entries.getProperty("jwt-secret")))
                .hasSize(48);
        assertThat(Base64.getDecoder().decode(entries.getProperty("internal-key")))
                .hasSize(32);
        assertThat(Base64.getDecoder().decode(entries.getProperty("encryption-key")))
                .hasSize(32);

        assertThat(auth.getProperty("datamine.security.jwt-secret")).isEqualTo(entries.getProperty("jwt-secret"));
        assertThat(auth.getProperty("datamine.security.internal-key")).isEqualTo(entries.getProperty("internal-key"));
        assertThat(auth.getProperty("datamine.encryption.key")).isNull();

        MockEnvironment gateway = env(dir, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret");
        processor.postProcessEnvironment(gateway, null);
        assertThat(gateway.getProperty("datamine.security.jwt-secret")).isEqualTo(entries.getProperty("jwt-secret"));
        assertThat(gateway.getProperty("datamine.security.internal-key")).isNull();

        MockEnvironment connections = env(dir, SecretsEnvironmentPostProcessor.NEEDED, ALL);
        processor.postProcessEnvironment(connections, null);
        assertThat(connections.getProperty("datamine.encryption.key")).isEqualTo(entries.getProperty("encryption-key"));
        assertThat(oldKeys(connections)).isEmpty();
        assertThat(Files.readString(file)).isEqualTo(text);
    }

    @Test
    void twoInstallationsNeverShareAKey(@TempDir Path other) {
        MockEnvironment a = env(dir, SecretsEnvironmentPostProcessor.NEEDED, ALL);
        MockEnvironment b = env(other, SecretsEnvironmentPostProcessor.NEEDED, ALL);
        processor.postProcessEnvironment(a, null);
        processor.postProcessEnvironment(b, null);
        for (Secret s : Secret.values()) {
            assertThat(a.getProperty(s.property)).isNotEqualTo(b.getProperty(s.property));
        }
    }

    @Test
    void servicesStartingTogetherAgreeOnTheKeys() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> starts = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                starts.add(pool.submit(() -> {
                    MockEnvironment env = env(dir, SecretsEnvironmentPostProcessor.NEEDED, ALL);
                    processor.postProcessEnvironment(env, null);
                    return env.getProperty("datamine.security.jwt-secret") + "|"
                            + env.getProperty("datamine.security.internal-key") + "|"
                            + env.getProperty("datamine.encryption.key");
                }));
            }
            Set<String> seen = new HashSet<>();
            for (Future<String> start : starts) {
                seen.add(start.get());
            }
            assertThat(seen).hasSize(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void theLogSaysWhereEachSecretCameFromButNeverItsValue(CapturedOutput output) throws IOException {
        Path fresh = dir.resolve("fresh");
        MockEnvironment made = env(fresh, SecretsEnvironmentPostProcessor.NEEDED, ALL);
        processor.postProcessEnvironment(made, null);
        assertThat(output)
                .contains("Secrets: jwt-secret, internal-key and encryption-key from the key file "
                        + fresh.resolve("datamine.keys").toAbsolutePath());

        String jwt = "jwt-from-the-variable-0123456789-0123456789";
        Files.writeString(dir.resolve("datamine.keys"), "encryption-old-keys=an-older-key-0123456789\n");
        MockEnvironment env = env(dir, SecretsEnvironmentPostProcessor.NEEDED, ALL, "DATAMINE_JWT_SECRET", jwt);
        processor.postProcessEnvironment(env, null);
        assertThat(output)
                .contains("Secrets: jwt-secret from DATAMINE_JWT_SECRET; internal-key and encryption-key from the key"
                        + " file " + dir.resolve("datamine.keys").toAbsolutePath() + "; 1 older encryption key")
                .doesNotContain(jwt)
                .doesNotContain("an-older-key-0123456789");
        for (MockEnvironment e : List.of(made, env)) {
            assertThat(output)
                    .doesNotContain(e.getProperty("datamine.security.internal-key"))
                    .doesNotContain(e.getProperty("datamine.encryption.key"));
        }
    }

    @Test
    void aPropertyComesFirstThenTheVariableThenItsFileAndTheKeyFileLast() throws IOException {
        Path jwtFile = dir.resolve("jwt.txt");
        Files.writeString(jwtFile, "jwt-from-a-file-0123456789-0123456789\n");
        MockEnvironment env = env(
                dir,
                SecretsEnvironmentPostProcessor.NEEDED,
                "jwt-secret, internal-key",
                "DATAMINE_JWT_SECRET_FILE",
                jwtFile.toString(),
                "DATAMINE_INTERNAL_KEY",
                " internal-key-from-the-variable ");
        processor.postProcessEnvironment(env, null);
        assertThat(env.getProperty("datamine.security.jwt-secret")).isEqualTo("jwt-from-a-file-0123456789-0123456789");
        assertThat(env.getProperty("datamine.security.internal-key")).isEqualTo("internal-key-from-the-variable");
        assertThat(dir.resolve("datamine.keys")).doesNotExist();

        MockEnvironment both = env(
                dir,
                SecretsEnvironmentPostProcessor.NEEDED,
                "jwt-secret",
                "datamine.security.jwt-secret",
                "jwt-from-the-property-0123456789-0123456789",
                "DATAMINE_JWT_SECRET",
                "jwt-from-the-variable-0123456789-0123456789",
                "DATAMINE_JWT_SECRET_FILE",
                jwtFile.toString());
        processor.postProcessEnvironment(both, null);
        assertThat(both.getProperty("datamine.security.jwt-secret"))
                .isEqualTo("jwt-from-the-property-0123456789-0123456789");

        MockEnvironment variable = env(
                dir,
                SecretsEnvironmentPostProcessor.NEEDED,
                "jwt-secret",
                "DATAMINE_JWT_SECRET",
                "jwt-from-the-variable-0123456789-0123456789",
                "DATAMINE_JWT_SECRET_FILE",
                jwtFile.toString());
        processor.postProcessEnvironment(variable, null);
        assertThat(variable.getProperty("datamine.security.jwt-secret"))
                .isEqualTo("jwt-from-the-variable-0123456789-0123456789");

        // a blank variable counts as not set (Docker Compose passes ${X:-} as an empty one)
        MockEnvironment blank =
                env(dir, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret", "DATAMINE_JWT_SECRET", " ");
        processor.postProcessEnvironment(blank, null);
        assertThat(blank.getProperty("datamine.security.jwt-secret")).hasSize(64);
        assertThat(dir.resolve("datamine.keys")).exists();
    }

    @Test
    void theKeyFileCanBeAnywhere() {
        Path file = dir.resolve("keys/elsewhere.keys");
        MockEnvironment env =
                env(dir, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret", "DATAMINE_KEY_FILE", file.toString());
        processor.postProcessEnvironment(env, null);
        assertThat(file).exists();
        assertThat(dir.resolve("datamine.keys")).doesNotExist();
    }

    @Test
    void theDevelopmentValuesOf11AreRefusedWhereverTheyComeFrom() throws IOException {
        for (Secret s : Secret.values()) {
            MockEnvironment env =
                    env(dir, SecretsEnvironmentPostProcessor.NEEDED, s.fileEntry, s.variable, s.developmentValue);
            assertThatThrownBy(() -> processor.postProcessEnvironment(env, null))
                    .isInstanceOf(SecretException.class)
                    .hasMessageStartingWith(s.label + " from " + s.variable + " is DataMine 1.1's development value")
                    .satisfies(e -> assertThat(((SecretException) e).getAction())
                            .contains("Remove it")
                            .contains("openssl rand -base64 " + s.generatedBytes));
        }
        assertThat(dir.resolve("datamine.keys")).doesNotExist();

        Files.writeString(dir.resolve("datamine.keys"), "jwt-secret=" + Secret.JWT_SECRET.developmentValue + "\n");
        MockEnvironment env = env(dir, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret");
        assertThatThrownBy(() -> processor.postProcessEnvironment(env, null))
                .isInstanceOf(SecretException.class)
                .hasMessageContaining(
                        "from the key file " + dir.resolve("datamine.keys").toAbsolutePath());
    }

    @Test
    void valuesThatAreTooShortAreRefused() {
        assertThat(refused(Secret.JWT_SECRET, "x".repeat(31))).contains("needs at least 32 characters");
        assertThat(accepted(Secret.JWT_SECRET, "x".repeat(32))).isTrue();
        assertThat(refused(Secret.INTERNAL_KEY, "x".repeat(15))).contains("needs at least 16 characters");
        assertThat(accepted(Secret.INTERNAL_KEY, "x".repeat(16))).isTrue();
        assertThat(refused(Secret.ENCRYPTION_KEY, "x".repeat(15))).contains("needs at least 16 characters");
        assertThat(accepted(Secret.ENCRYPTION_KEY, "x".repeat(16))).isTrue();
    }

    @Test
    void anEntryMissingFromTheKeyFileIsAddedAndTheRestKept() throws IOException {
        Path file = dir.resolve("datamine.keys");
        String jwt = "jwt-written-by-an-administrator-0123456789";
        Files.writeString(file, "# mine\njwt-secret=" + jwt + "\nencryption-old-keys=an-old-key-0123456789\n");
        MockEnvironment env = env(dir, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret, internal-key");
        processor.postProcessEnvironment(env, null);

        assertThat(env.getProperty("datamine.security.jwt-secret")).isEqualTo(jwt);
        Properties entries = new Properties();
        entries.load(new StringReader(Files.readString(file)));
        assertThat(entries.getProperty("jwt-secret")).isEqualTo(jwt);
        assertThat(entries.getProperty("internal-key")).isEqualTo(env.getProperty("datamine.security.internal-key"));
        assertThat(entries.getProperty("encryption-key")).isNotBlank();
        assertThat(entries.getProperty("encryption-old-keys")).isEqualTo("an-old-key-0123456789");
    }

    @Test
    void olderEncryptionKeysComeFromEverywhereButNeverIncludeTheCurrentOne() throws IOException {
        Files.writeString(
                dir.resolve("datamine.keys"),
                "encryption-key=key-in-the-key-file-0123\nencryption-old-keys=old-key-in-the-key-file-0123\n");
        Path oldKeysFile = dir.resolve("old-keys.txt");
        Files.writeString(oldKeysFile, "old-key-in-a-file-0123\nthe-current-key-0123456\n");
        MockEnvironment env = env(
                dir,
                SecretsEnvironmentPostProcessor.NEEDED,
                "encryption-key",
                "DATAMINE_ENCRYPTION_KEY",
                "the-current-key-0123456",
                "DATAMINE_ENCRYPTION_OLD_KEYS",
                "old-key-from-the-variable-0123, the-current-key-0123456",
                "DATAMINE_ENCRYPTION_OLD_KEYS_FILE",
                oldKeysFile.toString());
        processor.postProcessEnvironment(env, null);

        assertThat(env.getProperty("datamine.encryption.key")).isEqualTo("the-current-key-0123456");
        // the key file's own key was the one in use before DATAMINE_ENCRYPTION_KEY was set: it still decrypts
        assertThat(oldKeys(env))
                .containsExactly(
                        "old-key-from-the-variable-0123",
                        "old-key-in-a-file-0123",
                        "old-key-in-the-key-file-0123",
                        "key-in-the-key-file-0123");
    }

    @Test
    void aSecretFileThatCannotBeReadStopsTheStart() {
        MockEnvironment env = env(
                dir,
                SecretsEnvironmentPostProcessor.NEEDED,
                "jwt-secret",
                "DATAMINE_JWT_SECRET_FILE",
                dir.resolve("missing.txt").toString());
        assertThatThrownBy(() -> processor.postProcessEnvironment(env, null))
                .isInstanceOf(SecretException.class)
                .hasMessageContaining("DATAMINE_JWT_SECRET_FILE names the file")
                .hasMessageContaining("missing.txt");
    }

    @Test
    void aKeyFileThatCannotBeReadSaysWhatToDo() throws IOException {
        Path blocker = dir.resolve("not-a-folder");
        Files.writeString(blocker, "a file where the key file's folder should be");
        MockEnvironment env = env(
                dir,
                SecretsEnvironmentPostProcessor.NEEDED,
                "jwt-secret",
                "DATAMINE_KEY_FILE",
                blocker.resolve("datamine.keys").toString());
        assertThatThrownBy(() -> processor.postProcessEnvironment(env, null))
                .isInstanceOf(SecretException.class)
                .hasMessageStartingWith("DataMine cannot read its key file")
                .satisfies(e -> assertThat(((SecretException) e).getAction()).contains("DATAMINE_KEY_FILE"));
    }

    @Test
    void aKeyFileThatCannotBeWrittenSaysWhatToDo() throws IOException {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        Path readOnly = Files.createDirectory(dir.resolve("read-only"));
        Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("r-xr-xr-x"));
        try {
            assumeFalse(Files.isWritable(readOnly), "permissions do not apply to this user");
            MockEnvironment env = env(readOnly, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret");
            assertThatThrownBy(() -> processor.postProcessEnvironment(env, null))
                    .isInstanceOf(SecretException.class)
                    .hasMessageStartingWith("DataMine cannot write its key file")
                    .satisfies(e -> assertThat(((SecretException) e).getAction())
                            .contains("DATAMINE_KEY_FILE")
                            .contains("DATAMINE_JWT_SECRET"));
        } finally {
            Files.setPosixFilePermissions(readOnly, PosixFilePermissions.fromString("rwxr-xr-x"));
        }
    }

    @Test
    void anUnknownSecretNameIsAMistakeInTheApplication() {
        MockEnvironment env = env(dir, SecretsEnvironmentPostProcessor.NEEDED, "jwt-secret, passwords");
        assertThatThrownBy(() -> processor.postProcessEnvironment(env, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("'passwords'");
    }

    @Test
    void theKeyFileEscapesWhatPropertiesFilesWouldReadOtherwise() {
        assertThat(KeyFile.escape("a=b:c d\\e", false)).isEqualTo("a=b:c d\\\\e");
        assertThat(KeyFile.escape("a=b:c d#e", true)).isEqualTo("a\\=b\\:c\\ d\\#e");
    }

    @Test
    void theFailureReportSaysWhatIsWrongAndWhatToDo() {
        FailureAnalysis analysis = new SecretFailureAnalyzer()
                .analyze(new IllegalStateException("wrapped", new SecretException("what is wrong", "what to do")));
        assertThat(analysis.getDescription()).isEqualTo("what is wrong");
        assertThat(analysis.getAction()).isEqualTo("what to do");
    }

    @Test
    void aRealStartWithADevelopmentValueStopsWithTheReport(CapturedOutput output) {
        SpringApplication application = new SpringApplication(Empty.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        assertThatThrownBy(() -> {
                    try (ConfigurableApplicationContext ignored = application.run(
                            "--" + SecretsEnvironmentPostProcessor.NEEDED + "=jwt-secret",
                            "--DATAMINE_JWT_SECRET=" + Secret.JWT_SECRET.developmentValue,
                            "--DATAMINE_DATA_DIR=" + dir)) {
                        // not reached
                    }
                })
                .isInstanceOf(SecretException.class);
        assertThat(output.toString())
                .contains("APPLICATION FAILED TO START")
                .contains("The JWT secret from DATAMINE_JWT_SECRET is DataMine 1.1's development value")
                .contains("openssl rand -base64 48");
    }

    @Test
    void aRealStartPublishesTheSecretsBeforeAnythingReadsThem() {
        SpringApplication application = new SpringApplication(Empty.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        try (ConfigurableApplicationContext context = application.run(
                "--" + SecretsEnvironmentPostProcessor.NEEDED + "=" + ALL, "--DATAMINE_DATA_DIR=" + dir)) {
            assertThat(context.getEnvironment().getProperty("datamine.security.jwt-secret"))
                    .hasSize(64);
            assertThat(context.getEnvironment().getProperty("datamine.encryption.key"))
                    .hasSize(44);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class Empty {}

    private String refused(Secret secret, String value) {
        MockEnvironment env =
                env(dir, SecretsEnvironmentPostProcessor.NEEDED, secret.fileEntry, secret.variable, value);
        try {
            processor.postProcessEnvironment(env, null);
        } catch (SecretException e) {
            return e.getMessage();
        }
        throw new AssertionError(value + " was accepted");
    }

    private boolean accepted(Secret secret, String value) {
        MockEnvironment env =
                env(dir, SecretsEnvironmentPostProcessor.NEEDED, secret.fileEntry, secret.variable, value);
        processor.postProcessEnvironment(env, null);
        return value.equals(env.getProperty(secret.property));
    }

    private static List<String> oldKeys(MockEnvironment env) {
        return Binder.get(env)
                .bind(SecretsEnvironmentPostProcessor.OLD_KEYS, Bindable.listOf(String.class))
                .orElse(List.of());
    }

    private static MockEnvironment env(Path dataDir, String... properties) {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("DATAMINE_DATA_DIR", dataDir.toString());
        for (int i = 0; i < properties.length; i += 2) {
            env.setProperty(properties[i], properties[i + 1]);
        }
        return env;
    }
}
