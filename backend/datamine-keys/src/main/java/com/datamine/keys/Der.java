package com.datamine.keys;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * The few pieces of DER (ASN.1's distinguished encoding) an X.509 certificate is written in, for {@link
 * CertificateMaker}: the JDK reads certificates but has no public API to make one.
 */
final class Der {

    private static final DateTimeFormatter UTC_TIME = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'");
    private static final DateTimeFormatter GENERALIZED_TIME = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'");
    private static final Instant UTC_TIME_END = Instant.parse("2050-01-01T00:00:00Z");

    private Der() {}

    static byte[] sequence(byte[]... parts) {
        return tlv(0x30, concat(parts));
    }

    static byte[] set(byte[]... parts) {
        return tlv(0x31, concat(parts));
    }

    static byte[] bool(boolean value) {
        return tlv(0x01, new byte[] {(byte) (value ? 0xff : 0x00)});
    }

    static byte[] integer(BigInteger value) {
        return tlv(0x02, value.toByteArray());
    }

    static byte[] integer(long value) {
        return integer(BigInteger.valueOf(value));
    }

    /** A BIT STRING of whole bytes (a key, a signature). */
    static byte[] bitString(byte[] bytes) {
        return tlv(0x03, concat(new byte[] {0}, bytes));
    }

    /** A BIT STRING of named bits (key usage): bit 0 is the first byte's highest bit; trailing zeros left out. */
    static byte[] namedBits(int... bits) {
        int last = 0;
        for (int bit : bits) last = Math.max(last, bit);
        byte[] bytes = new byte[last / 8 + 1];
        for (int bit : bits) bytes[bit / 8] |= (byte) (0x80 >>> (bit % 8));
        int unused = 7 - (last % 8);
        return tlv(0x03, concat(new byte[] {(byte) unused}, bytes));
    }

    static byte[] octetString(byte[] bytes) {
        return tlv(0x04, bytes);
    }

    static byte[] utf8String(String value) {
        return tlv(0x0c, value.getBytes(StandardCharsets.UTF_8));
    }

    /** A time as X.509 wants it: UTCTime until 2049, GeneralizedTime from 2050. */
    static byte[] time(Instant instant) {
        var utc = instant.atOffset(ZoneOffset.UTC);
        return instant.isBefore(UTC_TIME_END)
                ? tlv(0x17, UTC_TIME.format(utc).getBytes(StandardCharsets.US_ASCII))
                : tlv(0x18, GENERALIZED_TIME.format(utc).getBytes(StandardCharsets.US_ASCII));
    }

    static byte[] oid(String dotted) {
        String[] parts = dotted.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(Integer.parseInt(parts[0]) * 40 + Integer.parseInt(parts[1]));
        for (int i = 2; i < parts.length; i++) {
            long value = Long.parseLong(parts[i]);
            byte[] base128 = new byte[10];
            int n = 0;
            do {
                base128[n++] = (byte) (value & 0x7f);
                value >>>= 7;
            } while (value != 0);
            for (int j = n - 1; j >= 0; j--) out.write(base128[j] | (j > 0 ? 0x80 : 0));
        }
        return tlv(0x06, out.toByteArray());
    }

    /** {@code [n] EXPLICIT}: the encoded value wrapped in a constructed context tag. */
    static byte[] explicit(int n, byte[] encoded) {
        return tlv(0xa0 | n, encoded);
    }

    /** {@code [n] IMPLICIT} for a primitive value (an IA5String or OCTET STRING): only the tag changes. */
    static byte[] implicit(int n, byte[] content) {
        return tlv(0x80 | n, content);
    }

    static byte[] tlv(int tag, byte[] content) {
        int length = content.length;
        byte[] header;
        if (length < 0x80) {
            header = new byte[] {(byte) tag, (byte) length};
        } else if (length <= 0xff) {
            header = new byte[] {(byte) tag, (byte) 0x81, (byte) length};
        } else if (length <= 0xffff) {
            header = new byte[] {(byte) tag, (byte) 0x82, (byte) (length >>> 8), (byte) length};
        } else {
            header = new byte[] {(byte) tag, (byte) 0x83, (byte) (length >>> 16), (byte) (length >>> 8), (byte) length};
        }
        return concat(header, content);
    }

    static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) out.writeBytes(part);
        return out.toByteArray();
    }
}
