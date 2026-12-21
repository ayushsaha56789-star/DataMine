package com.datamine.keys;

import java.io.ByteArrayInputStream;
import java.math.BigInteger;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Makes the certificates of an installation's own certificate authority: the authority itself and server
 * certificates it signs (ECDSA P-256 keys, SHA-256 signatures). {@link TlsFolder} keeps them.
 */
final class CertificateMaker {

    /** A certificate with its private key. */
    record Issued(X509Certificate certificate, PrivateKey key) {}

    private static final String ECDSA_WITH_SHA256 = "1.2.840.10045.4.3.2";
    private static final String ORGANIZATION = "2.5.4.10";
    private static final String COMMON_NAME = "2.5.4.3";
    private static final String SUBJECT_KEY_ID = "2.5.29.14";
    private static final String KEY_USAGE = "2.5.29.15";
    private static final String SUBJECT_ALT_NAME = "2.5.29.17";
    private static final String BASIC_CONSTRAINTS = "2.5.29.19";
    private static final String AUTHORITY_KEY_ID = "2.5.29.35";
    private static final String EXTENDED_KEY_USAGE = "2.5.29.37";
    private static final String SERVER_AUTH = "1.3.6.1.5.5.7.3.1";
    private static final int DIGITAL_SIGNATURE = 0;
    private static final int KEY_CERT_SIGN = 5;
    private static final int CRL_SIGN = 6;

    /** A host name (a wildcard only as the first label), or an IPv4 or IPv6 address. */
    private static final Pattern DNS_NAME =
            Pattern.compile("(\\*\\.)?[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?)*");

    private static final Pattern IPV4 = Pattern.compile("\\d{1,3}(\\.\\d{1,3}){3}");

    private final SecureRandom random;

    CertificateMaker(SecureRandom random) {
        this.random = random;
    }

    /** A certificate authority that signs server certificates only (no authorities below it). */
    Issued authority(String commonName, Instant from, Instant until) throws GeneralSecurityException {
        KeyPair keys = newKeys();
        byte[] name = name(commonName);
        byte[] keyId = keyId(keys.getPublic());
        List<byte[]> extensions = List.of(
                extension(BASIC_CONSTRAINTS, true, Der.sequence(Der.bool(true), Der.integer(0))),
                extension(KEY_USAGE, true, Der.namedBits(KEY_CERT_SIGN, CRL_SIGN)),
                extension(SUBJECT_KEY_ID, false, Der.octetString(keyId)));
        return new Issued(
                sign(name, name, keys.getPublic(), keys.getPrivate(), from, until, extensions), keys.getPrivate());
    }

    /** A server certificate for the given host names and addresses, signed by {@code authority}. */
    Issued server(Issued authority, String commonName, Collection<String> hosts, Instant from, Instant until)
            throws GeneralSecurityException {
        if (hosts.isEmpty()) throw new IllegalArgumentException("A server certificate needs at least one host");
        KeyPair keys = newKeys();
        List<byte[]> names = new ArrayList<>();
        for (String host : hosts) names.add(generalName(host));
        List<byte[]> extensions = List.of(
                extension(BASIC_CONSTRAINTS, true, Der.sequence()),
                extension(KEY_USAGE, true, Der.namedBits(DIGITAL_SIGNATURE)),
                extension(EXTENDED_KEY_USAGE, false, Der.sequence(Der.oid(SERVER_AUTH))),
                extension(SUBJECT_ALT_NAME, false, Der.sequence(names.toArray(byte[][]::new))),
                extension(SUBJECT_KEY_ID, false, Der.octetString(keyId(keys.getPublic()))),
                extension(
                        AUTHORITY_KEY_ID,
                        false,
                        Der.sequence(
                                Der.implicit(0, keyId(authority.certificate().getPublicKey())))));
        byte[] issuer = authority.certificate().getSubjectX500Principal().getEncoded();
        X509Certificate certificate =
                sign(issuer, name(commonName), keys.getPublic(), authority.key(), from, until, extensions);
        return new Issued(certificate, keys.getPrivate());
    }

    /**
     * The name as it goes in a certificate (lower case; an IPv6 address without brackets), or an exception saying
     * why it cannot.
     */
    static String host(String name) {
        String host = name.trim().toLowerCase(Locale.ROOT);
        if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
        if (isAddress(host)) {
            // one way of writing each address (::1 is 0:0:0:0:0:0:0:1), as Java reads it back from a certificate
            InetAddress address = address(host);
            if (address != null) return address.getHostAddress();
        } else if (DNS_NAME.matcher(host).matches() && host.length() <= 253) {
            return host;
        }
        throw new IllegalArgumentException("'" + name.trim() + "' is not a host name or an IP address");
    }

    static boolean isAddress(String host) {
        return IPV4.matcher(host).matches() || host.contains(":") && host.matches("[0-9a-f:.]+");
    }

    /** The address written in {@code host} (no name is looked up), or null when it is not a valid one. */
    private static InetAddress address(String host) {
        if (IPV4.matcher(host).matches()) {
            for (String part : host.split("\\.")) {
                if (Integer.parseInt(part) > 255) return null;
            }
        }
        try {
            return InetAddress.getByName(host);
        } catch (UnknownHostException e) {
            return null;
        }
    }

    static String pem(X509Certificate certificate) throws CertificateException {
        return pem("CERTIFICATE", certificate.getEncoded());
    }

    /** The key as PKCS #8, which Java, OpenSSL (nginx) and Node.js all read. */
    static String pem(PrivateKey key) {
        return pem("PRIVATE KEY", key.getEncoded());
    }

    static X509Certificate readCertificate(String pem) throws CertificateException {
        return (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)));
    }

    static PrivateKey readKey(String pem) throws GeneralSecurityException {
        String base64 = pem.replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        try {
            return KeyFactory.getInstance("EC")
                    .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(base64)));
        } catch (IllegalArgumentException e) {
            throw new GeneralSecurityException("not a PEM private key", e);
        }
    }

    /** True when {@code key} is the private key of {@code certificate}. */
    static boolean matches(PrivateKey key, X509Certificate certificate) {
        try {
            byte[] challenge = "DataMine".getBytes(StandardCharsets.US_ASCII);
            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(key);
            signer.update(challenge);
            byte[] signature = signer.sign();
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(certificate.getPublicKey());
            verifier.update(challenge);
            return verifier.verify(signature);
        } catch (GeneralSecurityException e) {
            return false;
        }
    }

    private KeyPair newKeys() throws GeneralSecurityException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"), random);
        return generator.generateKeyPair();
    }

    private X509Certificate sign(
            byte[] issuer,
            byte[] subject,
            PublicKey publicKey,
            PrivateKey issuerKey,
            Instant from,
            Instant until,
            List<byte[]> extensions)
            throws GeneralSecurityException {
        byte[] algorithm = Der.sequence(Der.oid(ECDSA_WITH_SHA256));
        byte[] serial = new byte[16];
        random.nextBytes(serial);
        serial[0] = (byte) ((serial[0] & 0x7f) | 0x01);
        byte[] tbs = Der.sequence(
                Der.explicit(0, Der.integer(2)),
                Der.integer(new BigInteger(serial)),
                algorithm,
                issuer,
                Der.sequence(Der.time(from), Der.time(until)),
                subject,
                publicKey.getEncoded(),
                Der.explicit(3, Der.sequence(extensions.toArray(byte[][]::new))));
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(issuerKey, random);
        signer.update(tbs);
        byte[] certificate = Der.sequence(tbs, algorithm, Der.bitString(signer.sign()));
        return (X509Certificate)
                CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(certificate));
    }

    private static byte[] name(String commonName) {
        return Der.sequence(
                Der.set(Der.sequence(Der.oid(ORGANIZATION), Der.utf8String("DataMine"))),
                Der.set(Der.sequence(Der.oid(COMMON_NAME), Der.utf8String(commonName))));
    }

    private static byte[] extension(String oid, boolean critical, byte[] value) {
        return critical
                ? Der.sequence(Der.oid(oid), Der.bool(true), Der.octetString(value))
                : Der.sequence(Der.oid(oid), Der.octetString(value));
    }

    /** A subjectAltName entry: dNSName [2] or iPAddress [7]. */
    private static byte[] generalName(String name) {
        String host = host(name);
        if (!isAddress(host)) return Der.implicit(2, host.getBytes(StandardCharsets.US_ASCII));
        return Der.implicit(7, address(host).getAddress());
    }

    /** RFC 5280's key identifier: the SHA-1 hash of the public key's point (04 || x || y). */
    private static byte[] keyId(PublicKey key) throws GeneralSecurityException {
        ECPublicKey ec = (ECPublicKey) key;
        int size = (ec.getParams().getCurve().getField().getFieldSize() + 7) / 8;
        byte[] point = Der.concat(
                new byte[] {4},
                fixed(ec.getW().getAffineX(), size),
                fixed(ec.getW().getAffineY(), size));
        return MessageDigest.getInstance("SHA-1").digest(point);
    }

    private static byte[] fixed(BigInteger value, int size) {
        byte[] bytes = value.toByteArray();
        if (bytes.length == size) return bytes;
        if (bytes.length > size) return Arrays.copyOfRange(bytes, bytes.length - size, bytes.length);
        byte[] padded = new byte[size];
        System.arraycopy(bytes, 0, padded, size - bytes.length, bytes.length);
        return padded;
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }
}
