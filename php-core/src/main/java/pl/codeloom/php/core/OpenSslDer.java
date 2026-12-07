package pl.codeloom.php.core;

import java.io.ByteArrayOutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;

/**
 * The DER that ext/openssl's key paths read and write: a strict reader (definite minimal lengths, as OpenSSL's
 * i2d re-encoding demands) and the writer of SubjectPublicKeyInfo / PKCS#8 / DigestInfo structures, plus PEM armour
 * with OpenSSL's 64-column lines.
 */
final class OpenSslDer {
    static final int INTEGER = 0x02, BIT_STRING = 0x03, OCTET_STRING = 0x04, NULL = 0x05, OID = 0x06,
            SEQUENCE = 0x30, CONTEXT_0 = 0xA0, CONTEXT_1 = 0xA1;

    private OpenSslDer() {
    }

    /** One DER element: its tag and the bounds of its contents in the buffer. */
    record Element(int tag, byte[] buffer, int start, int end) {
        byte[] contents() {
            return Arrays.copyOfRange(buffer, start, end);
        }

        /** The children of a constructed element, or null when they do not tile its contents exactly. */
        Element[] children() {
            return OpenSslDer.sequence(buffer, start, end);
        }

        /** An INTEGER's value (two's complement), or null when it is not a minimally encoded INTEGER. */
        BigInteger integer() {
            int length = end - start;
            if (tag != INTEGER || length == 0) {
                return null;
            }
            if (length > 1 && (buffer[start] == 0 && (buffer[start + 1] & 0x80) == 0
                    || buffer[start] == (byte) 0xFF && (buffer[start + 1] & 0x80) != 0)) {
                return null;
            }
            return new BigInteger(contents());
        }

        /** An OBJECT IDENTIFIER in dotted form, or null. */
        String oid() {
            if (tag != OID || end == start) {
                return null;
            }
            StringBuilder text = new StringBuilder();
            long value = 0;
            boolean first = true;
            for (int i = start; i < end; i++) {
                int b = buffer[i] & 0xFF;
                if (value == 0 && b == 0x80) {
                    return null;
                }
                value = (value << 7) | (b & 0x7F);
                if ((b & 0x80) == 0) {
                    if (first) {
                        int arc = value < 40 ? 0 : value < 80 ? 1 : 2;
                        text.append(arc).append('.').append(value - 40L * arc);
                        first = false;
                    } else {
                        text.append('.').append(value);
                    }
                    value = 0;
                } else if (i == end - 1 || value > (Long.MAX_VALUE >> 7)) {
                    return null;
                }
            }
            return text.toString();
        }
    }

    /** The single element that is the whole buffer, or null. */
    static Element parse(byte[] der) {
        Element[] all = sequence(der, 0, der.length);
        return all != null && all.length == 1 ? all[0] : null;
    }

    /** Elements tiling buffer[start, end) exactly, or null on any non-DER encoding. */
    static Element[] sequence(byte[] buffer, int start, int end) {
        java.util.List<Element> out = new java.util.ArrayList<>();
        int at = start;
        while (at < end) {
            int tag = buffer[at++] & 0xFF;
            if ((tag & 0x1F) == 0x1F || at >= end) {
                return null;
            }
            int first = buffer[at++] & 0xFF;
            long length;
            if (first < 0x80) {
                length = first;
            } else {
                int count = first & 0x7F;
                if (count == 0 || count > 4 || at + count > end || buffer[at] == 0) {
                    return null;
                }
                length = 0;
                for (int i = 0; i < count; i++) {
                    length = (length << 8) | (buffer[at++] & 0xFF);
                }
                if (length < 0x80) {
                    return null;
                }
            }
            if (length > end - at) {
                return null;
            }
            out.add(new Element(tag, buffer, at, at + (int) length));
            at += (int) length;
        }
        return out.toArray(new Element[0]);
    }

    // ------------------------------------------------------------------ writing

    static byte[] tlv(int tag, byte[] contents) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(contents.length + 6);
        out.write(tag);
        int length = contents.length;
        if (length < 0x80) {
            out.write(length);
        } else {
            int bytes = length > 0xFFFFFF ? 4 : length > 0xFFFF ? 3 : length > 0xFF ? 2 : 1;
            out.write(0x80 | bytes);
            for (int i = bytes - 1; i >= 0; i--) {
                out.write(length >>> (8 * i));
            }
        }
        out.writeBytes(contents);
        return out.toByteArray();
    }

    static byte[] seq(byte[]... parts) {
        return tlv(SEQUENCE, concat(parts));
    }

    static byte[] integer(BigInteger value) {
        return tlv(INTEGER, value.toByteArray());
    }

    static byte[] integer(long value) {
        return integer(BigInteger.valueOf(value));
    }

    static byte[] octets(byte[] value) {
        return tlv(OCTET_STRING, value);
    }

    /** A BIT STRING with no unused bits. */
    static byte[] bits(byte[] value) {
        byte[] contents = new byte[value.length + 1];
        System.arraycopy(value, 0, contents, 1, value.length);
        return tlv(BIT_STRING, contents);
    }

    static byte[] nul() {
        return new byte[] {NULL, 0};
    }

    static byte[] oid(String dotted) {
        String[] arcs = dotted.split("\\.");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeArc(out, Long.parseLong(arcs[0]) * 40 + Long.parseLong(arcs[1]));
        for (int i = 2; i < arcs.length; i++) {
            writeArc(out, Long.parseLong(arcs[i]));
        }
        return tlv(OID, out.toByteArray());
    }

    private static void writeArc(ByteArrayOutputStream out, long value) {
        int groups = 1;
        while ((value >>> (7 * groups)) != 0) {
            groups++;
        }
        for (int i = groups - 1; i >= 0; i--) {
            out.write((int) ((value >>> (7 * i)) & 0x7F) | (i > 0 ? 0x80 : 0));
        }
    }

    static byte[] concat(byte[]... parts) {
        int length = 0;
        for (byte[] part : parts) {
            length += part.length;
        }
        byte[] out = new byte[length];
        int at = 0;
        for (byte[] part : parts) {
            System.arraycopy(part, 0, out, at, part.length);
            at += part.length;
        }
        return out;
    }

    /** BN_bn2bin: a non-negative number's big-endian bytes without leading zeros (none for zero). */
    static byte[] unsigned(BigInteger value) {
        byte[] raw = value.toByteArray();
        int skip = 0;
        while (skip < raw.length && raw[skip] == 0) {
            skip++;
        }
        return Arrays.copyOfRange(raw, skip, raw.length);
    }

    /** BN_bn2binpad: big-endian, left-padded with zeros to length bytes. */
    static byte[] unsigned(BigInteger value, int length) {
        byte[] raw = unsigned(value);
        byte[] out = new byte[length];
        System.arraycopy(raw, 0, out, length - raw.length, raw.length);
        return out;
    }

    /** PEM_write_bio: the label's armour around base64 in 64-column lines, each ending in a newline. */
    static byte[] pem(String label, byte[] der) {
        String body = Base64.getEncoder().encodeToString(der);
        StringBuilder out = new StringBuilder(body.length() + body.length() / 64 + 64);
        out.append("-----BEGIN ").append(label).append("-----\n");
        for (int i = 0; i < body.length(); i += 64) {
            out.append(body, i, Math.min(body.length(), i + 64)).append('\n');
        }
        out.append("-----END ").append(label).append("-----\n");
        return out.toString().getBytes(StandardCharsets.US_ASCII);
    }
}
