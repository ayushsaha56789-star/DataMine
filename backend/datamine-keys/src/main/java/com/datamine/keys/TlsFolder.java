package com.datamine.keys;

import com.datamine.keys.CertificateMaker.Issued;

import java.io.IOException;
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
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.SecureRandom;
import java.security.cert.CertificateParsingException;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The installation's certificates ({@code DATAMINE_TLS_DIR}, by default {@code tls} in {@code DATAMINE_DATA_DIR}), made
 * by the first service that needs them and read by the others, as {@link KeyFile} does for the keys:
 *
 * <ul>
 *   <li>{@code ca.crt}, {@code ca.key}: the installation's own certificate authority, which signs the others. Trust
 *       {@code ca.crt} in a browser to open the UI without a warning.
 *   <li>{@code edge.crt}, {@code edge.key}: for the UI's address (HTTPS at the edge, {@code DATAMINE_TLS_HOSTS}).
 *   <li>{@code service.crt}, {@code service.key}: for the services, which then talk to each other over TLS.
 * </ul>
 *
 * <p>A certificate is made again when it is missing, does not name the hosts asked for, was signed by another
 * authority or has less than {@link #RENEW_BEFORE} left. Files are written while holding a lock ({@code tls.lock}) and
 * renamed into place whole. Where the file system has POSIX permissions the keys are readable by their owner only;
 * {@code edge.key} by the owner's group as well, for a web server in that group (the UI's nginx in Docker).
 */
final class TlsFolder {

    static final String CA_CERT = "ca.crt";
    static final String CA_KEY = "ca.key";
    static final String EDGE_CERT = "edge.crt";
    static final String EDGE_KEY = "edge.key";
    static final String SERVICE_CERT = "service.crt";
    static final String SERVICE_KEY = "service.key";

    static final Duration AUTHORITY_LIFE = Duration.ofDays(3650);
    /** The longest browsers accept for a certificate from an authority a user trusted (Safari's limit). */
    static final Duration EDGE_LIFE = Duration.ofDays(825);
    /** Seen only by DataMine's own services. */
    static final Duration SERVICE_LIFE = Duration.ofDays(3650);

    static final Duration RENEW_BEFORE = Duration.ofDays(60);
    /** A new authority means trusting it again, so it is made long before the old one ends. */
    static final Duration AUTHORITY_RENEW_BEFORE = Duration.ofDays(365);

    /** Certificates are valid from a little before they are made: clocks differ. */
    private static final Duration CLOCK_SKEW = Duration.ofHours(1);

    private final Path folder;
    private final CertificateMaker maker;
    private final SecureRandom random;

    TlsFolder(Path folder, SecureRandom random) {
        this.folder = folder.toAbsolutePath().normalize();
        this.random = random;
        this.maker = new CertificateMaker(random);
    }

    Path folder() {
        return folder;
    }

    Path path(String file) {
        return folder.resolve(file);
    }

    /**
     * Makes what is missing or outdated: the authority, and the edge certificate for {@code edgeHosts} (exactly
     * those) and the service certificate for {@code serviceHosts} (at least those) when they are not null.
     *
     * @return what was made, for the log ("the certificate authority", "the edge certificate"...); empty when nothing
     */
    List<String> ensure(List<String> edgeHosts, Collection<String> serviceHosts, Instant now) {
        try {
            if (upToDate(edgeHosts, serviceHosts, now)) return List.of();
        } catch (IOException e) {
            throw cannot("read", e);
        }
        synchronized (TlsFolder.class) {
            try {
                Files.createDirectories(folder);
                restrict(folder, "rwxr-x---");
                try (FileChannel channel = FileChannel.open(
                                folder.resolve("tls.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                        FileLock ignored = channel.lock()) {
                    return make(edgeHosts, serviceHosts, now);
                }
            } catch (IOException e) {
                throw cannot("write", e);
            } catch (GeneralSecurityException e) {
                throw new SecretException(
                        "DataMine cannot make its certificates: " + e.getMessage() + ".",
                        "Report this, with the Java version DataMine runs on.",
                        e);
            }
        }
    }

    private boolean upToDate(List<String> edgeHosts, Collection<String> serviceHosts, Instant now) throws IOException {
        Issued authority = read(CA_CERT, CA_KEY);
        if (!usable(authority, null, now, AUTHORITY_RENEW_BEFORE)) return false;
        if (edgeHosts != null && !edgeUsable(read(EDGE_CERT, EDGE_KEY), authority, edgeHosts, now)) return false;
        return serviceHosts == null || serviceUsable(read(SERVICE_CERT, SERVICE_KEY), authority, serviceHosts, now);
    }

    private List<String> make(List<String> edgeHosts, Collection<String> serviceHosts, Instant now)
            throws IOException, GeneralSecurityException {
        List<String> made = new ArrayList<>();
        Instant from = now.minus(CLOCK_SKEW);
        Issued authority = read(CA_CERT, CA_KEY);
        if (!usable(authority, null, now, AUTHORITY_RENEW_BEFORE)) {
            // a name of its own, to tell installations apart among the authorities a browser trusts
            byte[] id = new byte[4];
            random.nextBytes(id);
            authority = maker.authority(
                    "DataMine installation CA " + HexFormat.of().formatHex(id), from, now.plus(AUTHORITY_LIFE));
            write(CA_KEY, CertificateMaker.pem(authority.key()), "rw-------");
            write(CA_CERT, CertificateMaker.pem(authority.certificate()), "rw-r--r--");
            made.add("the certificate authority (" + CA_CERT + ")");
        }
        if (edgeHosts != null) {
            Issued edge = read(EDGE_CERT, EDGE_KEY);
            if (!edgeUsable(edge, authority, edgeHosts, now)) {
                edge = maker.server(authority, edgeHosts.get(0), edgeHosts, from, now.plus(EDGE_LIFE));
                write(EDGE_KEY, CertificateMaker.pem(edge.key()), "rw-r-----");
                write(EDGE_CERT, CertificateMaker.pem(edge.certificate()), "rw-r--r--");
                made.add("the certificate for " + String.join(", ", edgeHosts) + " (" + EDGE_CERT + ")");
            }
        }
        if (serviceHosts != null) {
            Issued service = read(SERVICE_CERT, SERVICE_KEY);
            if (!serviceUsable(service, authority, serviceHosts, now)) {
                // the hosts other services asked for stay in it: they use this certificate too
                Set<String> hosts = new LinkedHashSet<>();
                if (usable(service, authority, now, Duration.ZERO)) hosts.addAll(hosts(service.certificate()));
                for (String host : serviceHosts) hosts.add(CertificateMaker.host(host));
                service = maker.server(authority, "DataMine services", hosts, from, now.plus(SERVICE_LIFE));
                write(SERVICE_KEY, CertificateMaker.pem(service.key()), "rw-------");
                write(SERVICE_CERT, CertificateMaker.pem(service.certificate()), "rw-r--r--");
                made.add("the services' certificate (" + SERVICE_CERT + ")");
            }
        }
        return made;
    }

    private static boolean edgeUsable(Issued edge, Issued authority, List<String> hosts, Instant now) {
        return usable(edge, authority, now, RENEW_BEFORE)
                && Set.copyOf(hosts(edge.certificate())).equals(normalized(hosts));
    }

    private static boolean serviceUsable(Issued service, Issued authority, Collection<String> hosts, Instant now) {
        return usable(service, authority, now, RENEW_BEFORE)
                && Set.copyOf(hosts(service.certificate())).containsAll(normalized(hosts));
    }

    /**
     * True when the certificate and its key belong together, it was signed by {@code authority} (null: by itself) and
     * it is valid for longer than {@code margin}.
     */
    private static boolean usable(Issued issued, Issued authority, Instant now, Duration margin) {
        if (issued == null) return false;
        X509Certificate certificate = issued.certificate();
        try {
            certificate.verify((authority == null ? certificate : authority.certificate()).getPublicKey());
        } catch (GeneralSecurityException e) {
            return false;
        }
        return CertificateMaker.matches(issued.key(), certificate)
                && certificate.getNotAfter().toInstant().isAfter(now.plus(margin))
                && !certificate.getNotBefore().toInstant().isAfter(now);
    }

    static List<String> hosts(X509Certificate certificate) {
        List<String> hosts = new ArrayList<>();
        try {
            Collection<List<?>> names = certificate.getSubjectAlternativeNames();
            if (names == null) return hosts;
            for (List<?> name : names) {
                Object type = name.get(0);
                if (type instanceof Integer t && (t == 2 || t == 7))
                    hosts.add(CertificateMaker.host((String) name.get(1)));
            }
        } catch (CertificateParsingException | IllegalArgumentException e) {
            return List.of();
        }
        return hosts;
    }

    private static Set<String> normalized(Collection<String> hosts) {
        Set<String> set = new LinkedHashSet<>();
        for (String host : hosts) set.add(CertificateMaker.host(host));
        return set;
    }

    /** The certificate and key in these files, or null when either is missing or cannot be read as one. */
    private Issued read(String certificateFile, String keyFile) throws IOException {
        try {
            X509Certificate certificate = CertificateMaker.readCertificate(
                    Files.readString(path(certificateFile), StandardCharsets.US_ASCII));
            PrivateKey key = CertificateMaker.readKey(Files.readString(path(keyFile), StandardCharsets.US_ASCII));
            return new Issued(certificate, key);
        } catch (NoSuchFileException | GeneralSecurityException | IllegalArgumentException e) {
            // missing, or not a certificate and key DataMine made: made again
            return null;
        }
    }

    private void write(String file, String text, String permissions) throws IOException {
        Path target = path(file);
        Path temporary = Files.createTempFile(folder, "." + file + "-", ".tmp");
        try {
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                channel.write(ByteBuffer.wrap(text.getBytes(StandardCharsets.US_ASCII)));
                channel.force(true);
            }
            restrict(temporary, permissions);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    private static void restrict(Path path, String permissions) throws IOException {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        } catch (UnsupportedOperationException e) {
            // Windows: the folder's own access list applies
        }
    }

    private SecretException cannot(String what, IOException e) {
        return new SecretException(
                "DataMine cannot " + what + " its certificates in " + folder + ": " + e.getMessage() + ".",
                "Let the user DataMine runs as " + what + " there, or set DATAMINE_TLS_DIR to another place.",
                e);
    }
}
