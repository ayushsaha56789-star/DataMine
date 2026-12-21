package com.datamine.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.mock.env.MockEnvironment;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertPathValidator;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.PKIXParameters;
import java.security.cert.TrustAnchor;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;

class TlsTest {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final List<String> EDGE = List.of("localhost", "127.0.0.1");

    @TempDir
    Path dir;

    @Test
    void theAuthorityMaySignOnlyServerCertificates() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        folder.ensure(EDGE, null, Instant.now());
        X509Certificate ca = certificate(folder, TlsFolder.CA_CERT);

        assertThat(ca.getBasicConstraints()).isZero(); // an authority, with none below it
        assertThat(ca.getKeyUsage()[5]).as("keyCertSign").isTrue();
        assertThat(ca.getSubjectX500Principal()).isEqualTo(ca.getIssuerX500Principal());
        assertThat(ca.getSubjectX500Principal().getName())
                .matches("CN=DataMine installation CA [0-9a-f]{8},O=DataMine");
        ca.verify(ca.getPublicKey());
        assertThat(Duration.between(Instant.now(), ca.getNotAfter().toInstant()))
                .isGreaterThan(Duration.ofDays(3640));
    }

    @Test
    void theEdgeCertificateNamesTheHostsAndChainsToTheAuthority() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        folder.ensure(
                List.of("datamine.example.com", "*.datamine.example.com", "10.0.0.5", "[::1]"), null, Instant.now());
        X509Certificate ca = certificate(folder, TlsFolder.CA_CERT);
        X509Certificate edge = certificate(folder, TlsFolder.EDGE_CERT);

        assertThat(TlsFolder.hosts(edge))
                .containsExactly("datamine.example.com", "*.datamine.example.com", "10.0.0.5", "0:0:0:0:0:0:0:1");
        assertThat(edge.getBasicConstraints()).isEqualTo(-1);
        assertThat(edge.getKeyUsage()[0]).as("digitalSignature").isTrue();
        assertThat(edge.getExtendedKeyUsage()).containsExactly("1.3.6.1.5.5.7.3.1");
        assertThat(edge.getSubjectX500Principal().getName()).isEqualTo("CN=datamine.example.com,O=DataMine");
        assertThat(Duration.between(Instant.now(), edge.getNotAfter().toInstant()))
                .isLessThanOrEqualTo(TlsFolder.EDGE_LIFE);

        PKIXParameters parameters = new PKIXParameters(Set.of(new TrustAnchor(ca, null)));
        parameters.setRevocationEnabled(false);
        parameters.setDate(new Date());
        CertPathValidator.getInstance("PKIX")
                .validate(CertificateFactory.getInstance("X.509").generateCertPath(List.of(edge)), parameters);
    }

    @Test
    void aClientThatTrustsTheAuthorityConnectsByNameAndByAddress() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        folder.ensure(null, TlsEnvironmentPostProcessor.SERVICE_HOSTS, Instant.now());
        HttpsServer server = server(folder);
        try {
            HttpClient client =
                    HttpClient.newBuilder().sslContext(trusting(folder)).build();
            int port = server.getAddress().getPort();
            for (String host : List.of("localhost", "127.0.0.1")) {
                HttpResponse<String> response = client.send(
                        HttpRequest.newBuilder(URI.create("https://" + host + ":" + port + "/"))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
                assertThat(response.body()).as(host).isEqualTo("over TLS");
            }

            // another installation's authority is not trusted
            TlsFolder other = new TlsFolder(dir.resolve("other"), RANDOM);
            other.ensure(List.of("localhost"), null, Instant.now());
            HttpClient stranger =
                    HttpClient.newBuilder().sslContext(trusting(other)).build();
            assertThatThrownBy(() -> stranger.send(
                            HttpRequest.newBuilder(URI.create("https://localhost:" + port + "/"))
                                    .build(),
                            HttpResponse.BodyHandlers.ofString()))
                    .isInstanceOf(SSLHandshakeException.class);
        } finally {
            server.stop(0);
        }
    }

    @Test
    void addressesAreWrittenOneWayAndNamesAreChecked() {
        assertThat(CertificateMaker.host("[::1]")).isEqualTo("0:0:0:0:0:0:0:1");
        assertThat(CertificateMaker.host("0:0::1")).isEqualTo("0:0:0:0:0:0:0:1");
        assertThat(CertificateMaker.host(" DataMine.Example.COM ")).isEqualTo("datamine.example.com");
        assertThat(CertificateMaker.host("10.0.0.5")).isEqualTo("10.0.0.5");
        for (String wrong : List.of("10.0.0.256", "data mine", "::g", "https://x", "-x.example.com")) {
            assertThatThrownBy(() -> CertificateMaker.host(wrong))
                    .as(wrong)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void whatIsUpToDateIsKept() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        Instant now = Instant.now();
        assertThat(folder.ensure(EDGE, TlsEnvironmentPostProcessor.SERVICE_HOSTS, now))
                .hasSize(3);
        Map<String, String> before = contents(folder);

        // also when an address is written another way: ::1 comes back from the certificate as 0:0:0:0:0:0:0:1
        assertThat(folder.ensure(EDGE, TlsEnvironmentPostProcessor.SERVICE_HOSTS, now))
                .isEmpty();
        assertThat(folder.ensure(List.of("127.0.0.1", "LOCALHOST"), List.of("[0:0::1]", "auth-service"), now))
                .isEmpty();
        assertThat(contents(folder)).isEqualTo(before);
    }

    @Test
    void otherEdgeHostsMakeANewEdgeCertificateFromTheSameAuthority() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        Instant now = Instant.now();
        folder.ensure(EDGE, null, now);
        String authority = read(folder, TlsFolder.CA_CERT);

        assertThat(folder.ensure(List.of("datamine.test"), null, now))
                .containsExactly("the certificate for datamine.test (edge.crt)");
        assertThat(read(folder, TlsFolder.CA_CERT)).isEqualTo(authority);
        assertThat(TlsFolder.hosts(certificate(folder, TlsFolder.EDGE_CERT))).containsExactly("datamine.test");
    }

    @Test
    void theServicesCertificateKeepsTheHostsOtherServicesAskedFor() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        Instant now = Instant.now();
        folder.ensure(null, List.of("auth-service", "localhost"), now);
        folder.ensure(null, List.of("connection-service", "localhost"), now);

        assertThat(TlsFolder.hosts(certificate(folder, TlsFolder.SERVICE_CERT)))
                .containsExactlyInAnyOrder("auth-service", "connection-service", "localhost");
        assertThat(folder.ensure(null, List.of("auth-service"), now)).isEmpty();
    }

    @Test
    void certificatesAreRenewedBeforeTheyEnd() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        Instant now = Instant.now();
        folder.ensure(EDGE, Set.of("auth-service"), now);
        String authority = read(folder, TlsFolder.CA_CERT);

        Instant later =
                now.plus(TlsFolder.EDGE_LIFE).minus(TlsFolder.RENEW_BEFORE).plus(Duration.ofDays(1));
        assertThat(folder.ensure(EDGE, Set.of("auth-service"), later))
                .containsExactly("the certificate for localhost, 127.0.0.1 (edge.crt)");
        assertThat(read(folder, TlsFolder.CA_CERT)).isEqualTo(authority);

        // a new authority a year before the old one ends, and everything it signs with it
        Instant muchLater = now.plus(TlsFolder.AUTHORITY_LIFE)
                .minus(TlsFolder.AUTHORITY_RENEW_BEFORE)
                .plus(Duration.ofDays(1));
        assertThat(folder.ensure(EDGE, Set.of("auth-service"), muchLater)).hasSize(3);
        X509Certificate ca = certificate(folder, TlsFolder.CA_CERT);
        certificate(folder, TlsFolder.EDGE_CERT).verify(ca.getPublicKey());
        certificate(folder, TlsFolder.SERVICE_CERT).verify(ca.getPublicKey());
    }

    @Test
    void filesThatAreNotCertificatesAreMadeAgain() throws Exception {
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(TlsFolder.EDGE_CERT), "not a certificate");
        folder.ensure(EDGE, null, Instant.now());
        certificate(folder, TlsFolder.EDGE_CERT)
                .verify(certificate(folder, TlsFolder.CA_CERT).getPublicKey());
    }

    @Test
    void onlyTheOwnerReadsTheKeysAndItsGroupTheEdgeKey() throws Exception {
        assumeTrue(FileSystems.getDefault().supportedFileAttributeViews().contains("posix"));
        TlsFolder folder = new TlsFolder(dir.resolve("tls"), RANDOM);
        folder.ensure(EDGE, Set.of("auth-service"), Instant.now());
        assertThat(permissions(folder.folder())).isEqualTo("rwxr-x---");
        assertThat(permissions(folder.path(TlsFolder.CA_KEY))).isEqualTo("rw-------");
        assertThat(permissions(folder.path(TlsFolder.SERVICE_KEY))).isEqualTo("rw-------");
        assertThat(permissions(folder.path(TlsFolder.EDGE_KEY))).isEqualTo("rw-r-----");
        assertThat(permissions(folder.path(TlsFolder.CA_CERT))).isEqualTo("rw-r--r--");
    }

    @Test
    void servicesStartingTogetherShareOneAuthority() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            List<Future<?>> starts = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                String host = "service-" + i;
                starts.add(pool.submit(
                        () -> new TlsFolder(dir, new SecureRandom()).ensure(EDGE, Set.of(host), Instant.now())));
            }
            for (Future<?> start : starts) start.get();
        } finally {
            pool.shutdown();
        }
        TlsFolder folder = new TlsFolder(dir, RANDOM);
        X509Certificate ca = certificate(folder, TlsFolder.CA_CERT);
        certificate(folder, TlsFolder.EDGE_CERT).verify(ca.getPublicKey());
        certificate(folder, TlsFolder.SERVICE_CERT).verify(ca.getPublicKey());
    }

    @Test
    void nothingHappensUntilTlsIsTurnedOn() {
        MockEnvironment env = new MockEnvironment().withProperty("DATAMINE_TLS_DIR", dir.toString());
        processor().postProcessEnvironment(env, null);
        assertThat(env.getPropertySources().contains(TlsEnvironmentPostProcessor.PROPERTY_SOURCE))
                .isFalse();
        assertThat(dir.resolve(TlsFolder.CA_CERT)).doesNotExist();
    }

    @Test
    void httpsAtTheEdgeMakesTheEdgeCertificateOnly() throws Exception {
        MockEnvironment env = new MockEnvironment()
                .withProperty("DATAMINE_TLS", "on")
                .withProperty("DATAMINE_TLS_DIR", dir.toString());
        processor().postProcessEnvironment(env, null);
        assertThat(TlsFolder.hosts(certificate(new TlsFolder(dir, RANDOM), TlsFolder.EDGE_CERT)))
                .containsExactly("localhost", "127.0.0.1");
        assertThat(dir.resolve(TlsFolder.SERVICE_CERT)).doesNotExist();
        assertThat(env.getProperty("server.ssl.bundle")).isNull();
    }

    @Test
    void tlsBetweenTheServicesServesHttpsAndRegistersTheSecurePort() throws Exception {
        MockEnvironment env = new MockEnvironment()
                .withProperty("DATAMINE_INTERNAL_TLS", "On")
                .withProperty("DATAMINE_DATA_DIR", dir.toString())
                .withProperty("DATAMINE_INTERNAL_TLS_HOSTS", "auth.internal.example, 10.1.2.3")
                .withProperty("eureka.instance.hostname", "auth-service")
                .withProperty("server.port", "8081");
        processor().postProcessEnvironment(env, null);

        Path tls = dir.resolve("tls");
        assertThat(env.getProperty("server.ssl.bundle")).isEqualTo("datamine");
        assertThat(env.getProperty("spring.ssl.bundle.pem.datamine.keystore.certificate"))
                .isEqualTo(tls.resolve("service.crt").toUri().toString());
        assertThat(env.getProperty("spring.ssl.bundle.pem.datamine.truststore.certificate"))
                .isEqualTo(tls.resolve("ca.crt").toUri().toString());
        assertThat(Binder.get(env)
                        .bind("eureka.instance.secure-port", Integer.class)
                        .get())
                .isEqualTo(8081);
        assertThat(env.getProperty("eureka.instance.non-secure-port-enabled")).isEqualTo("false");
        assertThat(env.getProperty(TlsEnvironmentPostProcessor.INTERNAL)).isEqualTo("true");
        assertThat(TlsFolder.hosts(certificate(new TlsFolder(tls, RANDOM), TlsFolder.SERVICE_CERT)))
                .contains("auth-service", "api-gateway", "migration-service", "auth.internal.example", "10.1.2.3");
        assertThat(tls.resolve(TlsFolder.EDGE_CERT)).doesNotExist();
    }

    @Test
    void aPropertySetElsewhereWins() {
        MockEnvironment env = new MockEnvironment()
                .withProperty("DATAMINE_INTERNAL_TLS", "on")
                .withProperty("DATAMINE_TLS_DIR", dir.toString())
                .withProperty("server.ssl.bundle", "mine");
        processor().postProcessEnvironment(env, null);
        assertThat(env.getProperty("server.ssl.bundle")).isEqualTo("mine");
    }

    @Test
    void settingsDataMineDoesNotUnderstandStopTheStart() {
        assertThatThrownBy(() -> processor()
                        .postProcessEnvironment(new MockEnvironment().withProperty("DATAMINE_TLS", "maybe"), null))
                .isInstanceOf(SecretException.class)
                .hasMessageContaining("DATAMINE_TLS is 'maybe'");
        assertThatThrownBy(() -> processor()
                        .postProcessEnvironment(
                                new MockEnvironment()
                                        .withProperty("DATAMINE_TLS", "on")
                                        .withProperty("DATAMINE_TLS_DIR", dir.toString())
                                        .withProperty("DATAMINE_TLS_HOSTS", "datamine.example.com, https://x"),
                                null))
                .isInstanceOf(SecretException.class)
                .hasMessageContaining("'https://x' is not a host name or an IP address");
        assertThat(dir.resolve(TlsFolder.CA_CERT)).doesNotExist();
    }

    private static TlsEnvironmentPostProcessor processor() {
        return new TlsEnvironmentPostProcessor(Supplier::get);
    }

    private static HttpsServer server(TlsFolder folder) throws Exception {
        X509Certificate certificate = certificate(folder, TlsFolder.SERVICE_CERT);
        PrivateKey key = CertificateMaker.readKey(read(folder, TlsFolder.SERVICE_KEY));
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setKeyEntry("service", key, new char[0], new Certificate[] {certificate});
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, new char[0]);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);

        HttpsServer server = HttpsServer.create(new InetSocketAddress(0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.createContext("/", exchange -> {
            byte[] body = "over TLS".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        return server;
    }

    private static SSLContext trusting(TlsFolder folder) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("ca", certificate(folder, TlsFolder.CA_CERT));
        TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(store);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, trust.getTrustManagers(), null);
        return context;
    }

    private static X509Certificate certificate(TlsFolder folder, String file) throws Exception {
        return CertificateMaker.readCertificate(read(folder, file));
    }

    private static String read(TlsFolder folder, String file) throws IOException {
        return Files.readString(folder.path(file), StandardCharsets.US_ASCII);
    }

    private static Map<String, String> contents(TlsFolder folder) throws IOException {
        return Map.of(
                TlsFolder.CA_CERT, read(folder, TlsFolder.CA_CERT),
                TlsFolder.CA_KEY, read(folder, TlsFolder.CA_KEY),
                TlsFolder.EDGE_CERT, read(folder, TlsFolder.EDGE_CERT),
                TlsFolder.EDGE_KEY, read(folder, TlsFolder.EDGE_KEY),
                TlsFolder.SERVICE_CERT, read(folder, TlsFolder.SERVICE_CERT),
                TlsFolder.SERVICE_KEY, read(folder, TlsFolder.SERVICE_KEY));
    }

    private static String permissions(Path path) throws IOException {
        return PosixFilePermissions.toString(Files.getPosixFilePermissions(path));
    }
}
