package pl.codeloom.php.core;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.AlgorithmParameters;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.ECFieldFp;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.ECParameterSpec;
import java.security.spec.ECPoint;
import java.security.spec.ECPrivateKeySpec;
import java.security.spec.ECPublicKeySpec;
import java.security.spec.RSAKeyGenParameterSpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;

/**
 * ext/openssl's asymmetric keys (OpenSSLAsymmetricKey) for RSA and the NIST prime curves P-256, P-384 and P-521:
 * openssl_pkey_new (with the reference image's openssl.cnf: 2048 bits, RSA), PEM reading as
 * php_openssl_pkey_from_zval does it (PKCS#8, PKCS#1 and SEC1 private keys, SubjectPublicKeyInfo and PKCS#1 public
 * keys), PKCS#8 / SPKI export as OpenSSL 3 writes them, openssl_pkey_get_details, and openssl_sign / openssl_verify
 * with RSA PKCS#1 v1.5 (computed here, byte-identical) and ECDSA (DER signatures). OpenSSL's error queue gets what
 * OpenSSL raises on each failure modelled; whatever is not modelled (other key types and curves, encrypted PEM,
 * certificates, file:// paths, PSS) stops the request.
 */
public final class OpenSslKeys {
    /** The class of key objects. */
    public static final String KEY_CLASS = "OpenSSLAsymmetricKey";
    /** OPENSSL_KEYTYPE_RSA / _EC. */
    public static final long TYPE_RSA = 0, TYPE_EC = 3;

    private static final String RSA_OID = "1.2.840.113549.1.1.1";
    private static final String EC_OID = "1.2.840.10045.2.1";
    private static final BigInteger F4 = BigInteger.valueOf(65537);
    /** OBJ_sn2nid's short names. */
    private static final Set<String> SHORT_NAMES = Set.of((OpenSslTables.SHORT_NAMES_1 + " "
            + OpenSslTables.SHORT_NAMES_2).split(" "));

    /** The curves keys can be on here: OpenSSL's group name, its OID, the JCA's name. */
    enum Curve {
        P256("prime256v1", "1.2.840.10045.3.1.7", "secp256r1"),
        P384("secp384r1", "1.3.132.0.34", "secp384r1"),
        P521("secp521r1", "1.3.132.0.35", "secp521r1");

        final String name;
        final String oid;
        final ECParameterSpec params;
        /** The field's (and order's) byte length. */
        final int bytes;

        Curve(String name, String oid, String jca) {
            this.name = name;
            this.oid = oid;
            try {
                AlgorithmParameters parameters = AlgorithmParameters.getInstance("EC");
                parameters.init(new ECGenParameterSpec(jca));
                this.params = parameters.getParameterSpec(ECParameterSpec.class);
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(jca, e);
            }
            this.bytes = (params.getOrder().bitLength() + 7) / 8;
        }

        static Curve byName(String name) {
            for (Curve curve : values()) {
                if (curve.name.equals(name)) {
                    return curve;
                }
            }
            return null;
        }

        static Curve byOid(String oid) {
            for (Curve curve : values()) {
                if (curve.oid.equals(oid)) {
                    return curve;
                }
            }
            return null;
        }

        /** The point is on the curve (EC_POINT_oct2point checks it). */
        boolean contains(BigInteger x, BigInteger y) {
            BigInteger p = ((ECFieldFp) params.getCurve().getField()).getP();
            if (x.signum() < 0 || y.signum() < 0 || x.compareTo(p) >= 0 || y.compareTo(p) >= 0) {
                return false;
            }
            BigInteger right = x.pow(3).add(params.getCurve().getA().multiply(x)).add(params.getCurve().getB()).mod(p);
            return y.multiply(y).mod(p).equals(right);
        }
    }

    /**
     * An OpenSSLAsymmetricKey's EVP_PKEY with the object's is_private flag. RSA keys keep their numbers (a public
     * key only n and e); EC keys their curve, public point and (private) scalar.
     */
    public static final class Key {
        final boolean isPrivate;
        final BigInteger n, e, d, p, q, dp, dq, qinv;
        final Curve curve;
        final BigInteger x, y, scalar;

        private Key(boolean isPrivate, BigInteger[] rsa, Curve curve, BigInteger x, BigInteger y, BigInteger scalar) {
            this.isPrivate = isPrivate;
            this.n = rsa == null ? null : rsa[0];
            this.e = rsa == null ? null : rsa[1];
            this.d = rsa == null || rsa.length < 8 ? null : rsa[2];
            this.p = rsa == null || rsa.length < 8 ? null : rsa[3];
            this.q = rsa == null || rsa.length < 8 ? null : rsa[4];
            this.dp = rsa == null || rsa.length < 8 ? null : rsa[5];
            this.dq = rsa == null || rsa.length < 8 ? null : rsa[6];
            this.qinv = rsa == null || rsa.length < 8 ? null : rsa[7];
            this.curve = curve;
            this.x = x;
            this.y = y;
            this.scalar = scalar;
        }

        static Key rsa(BigInteger[] numbers, boolean isPrivate) {
            return new Key(isPrivate, numbers, null, null, null, null);
        }

        static Key ec(Curve curve, BigInteger x, BigInteger y, BigInteger scalar, boolean isPrivate) {
            return new Key(isPrivate, null, curve, x, y, scalar);
        }

        boolean isRsa() {
            return n != null;
        }

        /** EVP_PKEY_bits. */
        int bits() {
            return isRsa() ? n.bitLength() : curve.params.getOrder().bitLength();
        }

        /** i2d_PUBKEY. */
        byte[] spki() {
            if (isRsa()) {
                return OpenSslDer.seq(OpenSslDer.seq(OpenSslDer.oid(RSA_OID), OpenSslDer.nul()),
                        OpenSslDer.bits(OpenSslDer.seq(OpenSslDer.integer(n), OpenSslDer.integer(e))));
            }
            return OpenSslDer.seq(OpenSslDer.seq(OpenSslDer.oid(EC_OID), OpenSslDer.oid(curve.oid)),
                    OpenSslDer.bits(point()));
        }

        /** The uncompressed public point. */
        byte[] point() {
            return OpenSslDer.concat(new byte[] {4}, OpenSslDer.unsigned(x, curve.bytes),
                    OpenSslDer.unsigned(y, curve.bytes));
        }

        /** i2d_PrivateKey as PKCS#8 (what PEM_write_bio_PrivateKey writes without a cipher). */
        byte[] pkcs8() {
            if (isRsa()) {
                byte[] rsa = OpenSslDer.seq(OpenSslDer.integer(0), OpenSslDer.integer(n), OpenSslDer.integer(e),
                        OpenSslDer.integer(d), OpenSslDer.integer(p), OpenSslDer.integer(q), OpenSslDer.integer(dp),
                        OpenSslDer.integer(dq), OpenSslDer.integer(qinv));
                return OpenSslDer.seq(OpenSslDer.integer(0),
                        OpenSslDer.seq(OpenSslDer.oid(RSA_OID), OpenSslDer.nul()), OpenSslDer.octets(rsa));
            }
            // SEC1 ECPrivateKey inside: no parameters (they are in the AlgorithmIdentifier), the public key kept
            byte[] sec1 = OpenSslDer.seq(OpenSslDer.integer(1), OpenSslDer.octets(OpenSslDer.unsigned(scalar, curve.bytes)),
                    OpenSslDer.tlv(OpenSslDer.CONTEXT_1, OpenSslDer.bits(point())));
            return OpenSslDer.seq(OpenSslDer.integer(0),
                    OpenSslDer.seq(OpenSslDer.oid(EC_OID), OpenSslDer.oid(curve.oid)), OpenSslDer.octets(sec1));
        }
    }

    private OpenSslKeys() {
    }

    /** openssl_get_curve_names(): EC_get_builtin_curves' short names. */
    public static Object curveNames(PhpHost host) {
        String[] names = OpenSslTables.CURVES.split(",");
        Object list = host.newArray(names.length);
        for (String name : names) {
            host.appendOwned(list, host.string(name.getBytes(StandardCharsets.US_ASCII)));
        }
        return list;
    }

    /** openssl_get_cert_locations() on the reference image (OPENSSLDIR /usr/lib/ssl, no openssl.cafile/capath). */
    public static Object certLocations(PhpHost host) {
        String[] pairs = {"default_cert_file", "/usr/lib/ssl/cert.pem", "default_cert_file_env", "SSL_CERT_FILE",
            "default_cert_dir", "/usr/lib/ssl/certs", "default_cert_dir_env", "SSL_CERT_DIR",
            "default_private_dir", "/usr/lib/ssl/private", "default_default_cert_area", "/usr/lib/ssl",
            "ini_cafile", "", "ini_capath", ""};
        Object out = host.newHash(pairs.length / 2);
        for (int i = 0; i < pairs.length; i += 2) {
            putBytes(host, out, pairs[i], pairs[i + 1].getBytes(StandardCharsets.US_ASCII));
        }
        return out;
    }

    // ------------------------------------------------------------------ php_openssl_pkey_from_zval

    /** The key of an OpenSSLAsymmetricKey object, or null for any other value. */
    public static Key keyOf(PhpHost host, Object value) {
        return host.internal(value) instanceof Key key ? key : null;
    }

    /**
     * php_openssl_pkey_from_zval: the key a value gives (an object, a PEM string, [key, passphrase]), or null for
     * PHP's NULL (its warning given, its errors queued). Throws the ValueError of a malformed key array.
     */
    public static Key fromValue(PhpHost host, OpenSslErrors errors, String function, Object value, boolean wantPublic) {
        if (host.isArray(value)) {
            Object phrase = host.get(value, 1L);
            if (phrase == CoreValues.MISSING) {
                throw host.error("ValueError", "Key array must be of the form array(0 => key, 1 => phrase)");
            }
            if (!(host.isString(phrase) || phrase == null || phrase instanceof Long || phrase instanceof Boolean
                    || phrase instanceof Double)) {
                throw OpenSslCiphers.unsupported(host, function + "() with a key array whose passphrase is not a scalar");
            }
            value = host.get(value, 0L);
            if (value == CoreValues.MISSING) {
                throw host.error("ValueError", "Key array must be of the form array(0 => key, 1 => phrase)");
            }
        }
        Key key = keyOf(host, value);
        if (key != null) {
            if (!wantPublic && !key.isPrivate) {
                host.warning(function + "(): Supplied key param is a public key");
                return null;
            }
            if (wantPublic && key.isPrivate) {
                host.warning(function + "(): Don't know how to get public key from this private key");
                return null;
            }
            return key;
        }
        if (host.isObject(value)) {
            throw OpenSslCiphers.unsupported(host, function + "() with a " + host.className(value) + " key argument");
        }
        if (!host.isString(value)) {
            return null;
        }
        byte[] text = host.bytes(value);
        if (text.length > 7 && new String(text, 0, 7, StandardCharsets.ISO_8859_1).equals("file://")) {
            throw OpenSslCiphers.unsupported(host, function + "() with a file:// key path");
        }
        if (wantPublic) {
            // the certificate attempt stores OpenSSL's queue, then restore_mark puts OPENSSL_G(errors) back
            errors.discardPending();
        }
        key = fromPem(host, function, text, wantPublic);
        if (key == null) {
            errors.pushStored(OpenSslErrors.DECODER_UNSUPPORTED);
        }
        return key;
    }

    /**
     * One PEM block: its label, its DER (null when the base64 does not decode), whether it is plain (only base64
     * lines, no headers such as Proc-Type) and whether its END line was found.
     */
    private record Block(String label, byte[] der, boolean plain, boolean terminated) {
    }

    /** The labels a reader skips: the other kind's keys, certificates in private mode, EC parameters. */
    private static boolean skipped(String label, boolean wantPublic) {
        if (label.equals("EC PARAMETERS")) {
            return true;
        }
        return wantPublic ? label.equals("PRIVATE KEY") || label.equals("RSA PRIVATE KEY")
                || label.equals("EC PRIVATE KEY")
                : label.equals("PUBLIC KEY") || label.equals("RSA PUBLIC KEY") || label.equals("CERTIFICATE");
    }

    /**
     * The key PEM_read_bio_PrivateKey / PEM_read_bio_PUBKEY finds: blocks no key decoder takes are skipped (so is
     * a wanted block whose DER does not decode), the first wanted block that decodes gives the key. Null when no
     * block gives one. Where OpenSSL's outcome is not modelled (a key type or label not modelled, encrypted PEM,
     * a certificate in public mode, a failure after a broken block, whose ASN.1 errors are not modelled) the
     * request stops.
     */
    private static Key fromPem(PhpHost host, String function, byte[] text, boolean wantPublic) {
        List<Block> blocks = blocks(text);
        if (wantPublic) {
            for (Block block : blocks) {
                if (block.label.contains("CERTIFICATE")) {
                    throw OpenSslCiphers.unsupported(host, function + "() with a certificate");
                }
            }
        }
        boolean broken = false;
        for (Block block : blocks) {
            String label = block.label;
            if (!block.terminated) {
                broken = true;
                break;
            }
            boolean decodes = wantPublic ? label.equals("PUBLIC KEY") || label.equals("RSA PUBLIC KEY")
                    : label.equals("PRIVATE KEY") || label.equals("RSA PRIVATE KEY") || label.equals("EC PRIVATE KEY");
            if (decodes) {
                if (!block.plain) {
                    throw OpenSslCiphers.unsupported(host, function + "() with an encrypted or annotated PEM key");
                }
                OpenSslDer.Element top = block.der == null ? null : OpenSslDer.parse(block.der);
                if (top == null || top.tag() != OpenSslDer.SEQUENCE || top.children() == null) {
                    broken = true;
                    continue;
                }
                Key key = decode(label, top.children());
                if (key == null) {
                    throw OpenSslCiphers.unsupported(host, function + "() with a " + label + " PEM block not modelled");
                }
                return key;
            }
            if (!skipped(label, wantPublic) && (label.contains("KEY") || label.contains("PARAMETERS"))) {
                throw OpenSslCiphers.unsupported(host, function + "() with a " + label + " PEM block");
            }
        }
        if (broken) {
            throw OpenSslCiphers.unsupported(host, function + "() with broken PEM data and no key");
        }
        return null;
    }

    /** The PEM blocks of a text, lines outside them ignored; an unterminated block ends the list. */
    private static List<Block> blocks(byte[] text) {
        String[] lines = new String(text, StandardCharsets.ISO_8859_1).split("\n", -1);
        List<Block> out = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            String line = stripCr(lines[i]);
            if (!line.startsWith("-----BEGIN ") || !line.endsWith("-----") || line.length() < 16) {
                continue;
            }
            String label = line.substring(11, line.length() - 5);
            String end = "-----END " + label + "-----";
            StringBuilder body = new StringBuilder();
            boolean plain = true;
            int j = i + 1;
            for (; j < lines.length; j++) {
                String inner = stripCr(lines[j]);
                if (inner.equals(end)) {
                    break;
                }
                for (int k = 0; k < inner.length(); k++) {
                    char c = inner.charAt(k);
                    plain &= c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9' || c == '+'
                            || c == '/' || c == '=';
                }
                body.append(inner);
            }
            if (j == lines.length) {
                out.add(new Block(label, null, false, false));
                return out;
            }
            byte[] der = null;
            if (plain) {
                try {
                    der = Base64.getDecoder().decode(body.toString());
                } catch (IllegalArgumentException e) {
                    der = null;
                }
            }
            out.add(new Block(label, der, plain, true));
            i = j;
        }
        return out;
    }

    private static String stripCr(String line) {
        return line.endsWith("\r") ? line.substring(0, line.length() - 1) : line;
    }

    /** A block's key from its top SEQUENCE's elements, or null when it is not one modelled here. */
    private static Key decode(String label, OpenSslDer.Element[] parts) {
        return switch (label) {
            case "RSA PRIVATE KEY" -> rsaPrivate(parts);
            case "EC PRIVATE KEY" -> ecPrivate(parts, null);
            case "RSA PUBLIC KEY" -> rsaPublic(parts);
            case "PUBLIC KEY" -> spki(parts);
            default -> pkcs8(parts);
        };
    }

    private static Key rsaPrivate(OpenSslDer.Element[] parts) {
        if (parts.length != 9) {
            return null;
        }
        BigInteger[] numbers = new BigInteger[8];
        BigInteger version = parts[0].integer();
        if (version == null || version.signum() != 0) {
            return null;
        }
        for (int i = 0; i < 8; i++) {
            numbers[i] = parts[i + 1].integer();
            if (numbers[i] == null || numbers[i].signum() <= 0) {
                return null;
            }
        }
        if (numbers[0].bitLength() < 512 || numbers[0].bitLength() > 16384) {
            return null;
        }
        return Key.rsa(numbers, true);
    }

    private static Key rsaPublic(OpenSslDer.Element[] parts) {
        if (parts.length != 2) {
            return null;
        }
        BigInteger n = parts[0].integer();
        BigInteger e = parts[1].integer();
        if (n == null || e == null || n.signum() <= 0 || e.signum() <= 0 || n.bitLength() < 512
                || n.bitLength() > 16384) {
            return null;
        }
        return Key.rsa(new BigInteger[] {n, e}, false);
    }

    /** SEC1 ECPrivateKey; curve is the AlgorithmIdentifier's (PKCS#8) or null (then [0] names it). */
    private static Key ecPrivate(OpenSslDer.Element[] parts, Curve curve) {
        if (parts.length < 2 || parts[0].integer() == null || !parts[0].integer().equals(BigInteger.ONE)
                || parts[1].tag() != OpenSslDer.OCTET_STRING) {
            return null;
        }
        BigInteger scalar = new BigInteger(1, parts[1].contents());
        byte[] point = null;
        for (int i = 2; i < parts.length; i++) {
            OpenSslDer.Element[] inner = parts[i].children();
            if (inner == null || inner.length != 1) {
                return null;
            }
            if (parts[i].tag() == OpenSslDer.CONTEXT_0 && i == 2) {
                Curve named = Curve.byOid(inner[0].oid());
                if (named == null || curve != null && curve != named) {
                    return null;
                }
                curve = named;
            } else if (parts[i].tag() == OpenSslDer.CONTEXT_1 && i == parts.length - 1) {
                point = bitString(inner[0]);
            } else {
                return null;
            }
        }
        if (curve == null || point == null || scalar.signum() <= 0 || scalar.compareTo(curve.params.getOrder()) >= 0) {
            return null;
        }
        BigInteger[] xy = uncompressed(curve, point);
        return xy == null ? null : Key.ec(curve, xy[0], xy[1], scalar, true);
    }

    private static Key spki(OpenSslDer.Element[] parts) {
        if (parts.length != 2 || parts[0].tag() != OpenSslDer.SEQUENCE) {
            return null;
        }
        OpenSslDer.Element[] algorithm = parts[0].children();
        byte[] key = bitString(parts[1]);
        if (algorithm == null || algorithm.length != 2 || key == null) {
            return null;
        }
        String oid = algorithm[0].oid();
        if (RSA_OID.equals(oid) && algorithm[1].tag() == OpenSslDer.NULL && algorithm[1].start() == algorithm[1].end()) {
            OpenSslDer.Element inner = OpenSslDer.parse(key);
            OpenSslDer.Element[] numbers = inner == null || inner.tag() != OpenSslDer.SEQUENCE ? null : inner.children();
            return numbers == null ? null : rsaPublic(numbers);
        }
        if (EC_OID.equals(oid)) {
            Curve curve = Curve.byOid(algorithm[1].oid());
            BigInteger[] xy = curve == null ? null : uncompressed(curve, key);
            return xy == null ? null : Key.ec(curve, xy[0], xy[1], null, false);
        }
        return null;
    }

    private static Key pkcs8(OpenSslDer.Element[] parts) {
        if (parts.length < 3 || parts.length > 4 || parts[0].integer() == null || parts[0].integer().signum() != 0
                || parts[1].tag() != OpenSslDer.SEQUENCE || parts[2].tag() != OpenSslDer.OCTET_STRING
                || parts.length == 4 && parts[3].tag() != OpenSslDer.CONTEXT_0) {
            return null;
        }
        OpenSslDer.Element[] algorithm = parts[1].children();
        OpenSslDer.Element inner = OpenSslDer.parse(parts[2].contents());
        if (algorithm == null || algorithm.length != 2 || inner == null || inner.tag() != OpenSslDer.SEQUENCE) {
            return null;
        }
        OpenSslDer.Element[] fields = inner.children();
        if (fields == null) {
            return null;
        }
        String oid = algorithm[0].oid();
        if (RSA_OID.equals(oid) && algorithm[1].tag() == OpenSslDer.NULL && algorithm[1].start() == algorithm[1].end()) {
            return rsaPrivate(fields);
        }
        if (EC_OID.equals(oid)) {
            Curve curve = Curve.byOid(algorithm[1].oid());
            return curve == null ? null : ecPrivate(fields, curve);
        }
        return null;
    }

    /** A BIT STRING's bytes when it has no unused bits, else null. */
    private static byte[] bitString(OpenSslDer.Element element) {
        if (element.tag() != OpenSslDer.BIT_STRING || element.end() == element.start()
                || element.buffer()[element.start()] != 0) {
            return null;
        }
        byte[] all = element.contents();
        return java.util.Arrays.copyOfRange(all, 1, all.length);
    }

    /** An uncompressed point on the curve, or null. */
    private static BigInteger[] uncompressed(Curve curve, byte[] point) {
        if (point.length != 1 + 2 * curve.bytes || point[0] != 4) {
            return null;
        }
        BigInteger x = new BigInteger(1, java.util.Arrays.copyOfRange(point, 1, 1 + curve.bytes));
        BigInteger y = new BigInteger(1, java.util.Arrays.copyOfRange(point, 1 + curve.bytes, point.length));
        return curve.contains(x, y) ? new BigInteger[] {x, y} : null;
    }

    // ------------------------------------------------------------------ openssl_pkey_new and the request config

    /** The parts of php_openssl_parse_config a key uses. */
    private record Config(int bits, int type, boolean encrypt, String curve) {
    }

    /**
     * php_openssl_parse_config with the reference image's openssl.cnf ([req] default_bits = 2048, no default_md,
     * x509_extensions = v3_ca, string_mask = utf8only, no encrypt_key). Null after its warning on FAILURE.
     */
    private static Config config(PhpHost host, OpenSslErrors errors, String function, Object options) {
        for (String key : new String[] {"config", "config_section_name", "x509_extensions", "req_extensions"}) {
            if (host.isString(option(host, options, key))) {
                throw OpenSslCiphers.unsupported(host, function + "() with the \"" + key + "\" option");
            }
        }
        Object bits = option(host, options, "private_key_bits");
        Object type = option(host, options, "private_key_type");
        Object encryptKey = option(host, options, "encrypt_key");
        boolean encrypt = encryptKey == CoreValues.MISSING || Boolean.TRUE.equals(encryptKey);
        if (encrypt && option(host, options, "encrypt_key_cipher") instanceof Long cipher && (cipher < 0 || cipher > 7)) {
            host.warning(function + "(): Unknown cipher algorithm for private key");
            return null;
        }
        // req->md_alg: "null", a known name, or else SHA-1 with php_openssl_store_errors (no default_md here)
        Object digest = option(host, options, "digest_alg");
        if (!host.isString(digest) || !OpenSslDigests.cString(host.bytes(digest)).equals("null")
                && OpenSslDigests.byName(host.bytes(digest), errors) == null) {
            errors.store();
        }
        String curve = null;
        Object curveName = option(host, options, "curve_name");
        if (host.isString(curveName)) {
            curve = OpenSslDigests.cString(host.bytes(curveName));
            if (!SHORT_NAMES.contains(curve)) {
                host.warning(function + "(): Unknown elliptic curve (short) name " + curve);
                return null;
            }
        }
        return new Config(bits instanceof Long l ? (int) (long) l : 2048, type instanceof Long l ? (int) (long) l : 0,
                encrypt, curve);
    }

    private static Object option(PhpHost host, Object options, String key) {
        if (options == null || !host.isArray(options)) {
            return CoreValues.MISSING;
        }
        return host.get(options, host.string(key.getBytes(StandardCharsets.US_ASCII)));
    }

    /** openssl_pkey_new(): an owned OpenSSLAsymmetricKey, or null for false. */
    public static Object generate(PhpHost host, OpenSslErrors errors, Object options) {
        for (String kind : new String[] {"rsa", "dsa", "dh", "ec", "x25519", "ed25519", "x448", "ed448"}) {
            if (host.isArray(option(host, options, kind))) {
                throw OpenSslCiphers.unsupported(host, "openssl_pkey_new() from \"" + kind + "\" key parameters");
            }
        }
        Config config = config(host, errors, "openssl_pkey_new", options);
        if (config == null) {
            return null;
        }
        int type = config.type;
        if ((type == 0 || type == 1 || type == 2) && config.bits < 384) {
            host.warning("openssl_pkey_new(): Private key length must be at least 384 bits, configured to "
                    + config.bits);
            return null;
        }
        if (type < 0 || type > 7) {
            host.warning("openssl_pkey_new(): Unsupported private key type");
            return null;
        }
        if (type != TYPE_RSA && type != TYPE_EC) {
            throw OpenSslCiphers.unsupported(host, "openssl_pkey_new() of key type " + type);
        }
        // php_openssl_load_rand_file: RAND_load_file of $HOME/.rnd, which the image lacks (RAND_status is fine)
        errors.push(OpenSslErrors.RAND_CANNOT_OPEN_FILE);
        Key key;
        if (type == TYPE_RSA) {
            if (config.bits < 512) {
                errors.pushStored(OpenSslErrors.PROV_KEY_SIZE_TOO_SMALL);
                return null;
            }
            if (config.bits > 16384) {
                throw OpenSslCiphers.unsupported(host, "openssl_pkey_new() of an RSA key over 16384 bits");
            }
            key = generateRsa(config.bits);
        } else {
            if (config.curve == null) {
                host.warning("openssl_pkey_new(): Missing configuration value: \"curve_name\" not set");
                return null;
            }
            Curve curve = Curve.byName(config.curve);
            if (curve == null) {
                throw OpenSslCiphers.unsupported(host, "openssl_pkey_new() on curve " + config.curve);
            }
            key = generateEc(curve);
        }
        return host.newInternalObject(KEY_CLASS, key);
    }

    private static Key generateRsa(int bits) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(new RSAKeyGenParameterSpec(bits, F4));
            RSAPrivateCrtKey key = (RSAPrivateCrtKey) generator.generateKeyPair().getPrivate();
            return Key.rsa(new BigInteger[] {key.getModulus(), key.getPublicExponent(), key.getPrivateExponent(),
                key.getPrimeP(), key.getPrimeQ(), key.getPrimeExponentP(), key.getPrimeExponentQ(),
                key.getCrtCoefficient()}, true);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("RSA", e);
        }
    }

    private static Key generateEc(Curve curve) {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(curve.params);
            KeyPair pair = generator.generateKeyPair();
            ECPoint w = ((ECPublicKey) pair.getPublic()).getW();
            return Key.ec(curve, w.getAffineX(), w.getAffineY(), ((ECPrivateKey) pair.getPrivate()).getS(), true);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(curve.name, e);
        }
    }

    // ------------------------------------------------------------------ export and details

    /**
     * openssl_pkey_export(): the PEM to assign to $output, or null for false. passphrase is null when not given.
     */
    public static byte[] export(PhpHost host, OpenSslErrors errors, Object keyValue, byte[] passphrase, Object options) {
        Key key = fromValue(host, errors, "openssl_pkey_export", keyValue, false);
        if (key == null) {
            host.warning("openssl_pkey_export(): Cannot get key from parameter 1");
            return null;
        }
        Config config = config(host, errors, "openssl_pkey_export", options);
        if (config == null) {
            return null;
        }
        if (passphrase != null && config.encrypt) {
            throw OpenSslCiphers.unsupported(host, "openssl_pkey_export() with a passphrase (an encrypted PKCS#8 key)");
        }
        return OpenSslDer.pem("PRIVATE KEY", key.pkcs8());
    }

    /** openssl_pkey_get_details(): bits, key (the PEM public key), the type's numbers, type. */
    public static Object details(PhpHost host, Key key) {
        Object out = host.newHash(4);
        put(host, out, "bits", (long) key.bits());
        putBytes(host, out, "key", OpenSslDer.pem("PUBLIC KEY", key.spki()));
        Object numbers = host.newHash(8);
        if (key.isRsa()) {
            putBytes(host, numbers, "n", OpenSslDer.unsigned(key.n));
            putBytes(host, numbers, "e", OpenSslDer.unsigned(key.e));
            if (key.isPrivate) {
                putBytes(host, numbers, "d", OpenSslDer.unsigned(key.d));
                putBytes(host, numbers, "p", OpenSslDer.unsigned(key.p));
                putBytes(host, numbers, "q", OpenSslDer.unsigned(key.q));
                putBytes(host, numbers, "dmp1", OpenSslDer.unsigned(key.dp));
                putBytes(host, numbers, "dmq1", OpenSslDer.unsigned(key.dq));
                putBytes(host, numbers, "iqmp", OpenSslDer.unsigned(key.qinv));
            }
            host.putOwned(out, host.string("rsa".getBytes(StandardCharsets.US_ASCII)), numbers);
        } else {
            putBytes(host, numbers, "curve_name", key.curve.name.getBytes(StandardCharsets.US_ASCII));
            putBytes(host, numbers, "curve_oid", key.curve.oid.getBytes(StandardCharsets.US_ASCII));
            putBytes(host, numbers, "x", OpenSslDer.unsigned(key.x));
            putBytes(host, numbers, "y", OpenSslDer.unsigned(key.y));
            if (key.isPrivate) {
                putBytes(host, numbers, "d", OpenSslDer.unsigned(key.scalar));
            }
            host.putOwned(out, host.string("ec".getBytes(StandardCharsets.US_ASCII)), numbers);
        }
        put(host, out, "type", key.isRsa() ? TYPE_RSA : TYPE_EC);
        return out;
    }

    private static void put(PhpHost host, Object array, String key, Object value) {
        host.put(array, host.string(key.getBytes(StandardCharsets.US_ASCII)), value);
    }

    private static void putBytes(PhpHost host, Object array, String key, byte[] value) {
        host.putOwned(array, host.string(key.getBytes(StandardCharsets.US_ASCII)), host.string(value));
    }

    // ------------------------------------------------------------------ openssl_sign / openssl_verify

    /**
     * The digest of an openssl_sign / openssl_verify algorithm argument (a name or an OPENSSL_ALGO_* number):
     * null after the "Unknown digest algorithm" warning; DEFAULT for 0 (the key type's default, SHA-256).
     */
    public static Object digestFor(PhpHost host, OpenSslErrors errors, String function, byte[] name, long algo) {
        OpenSslDigests.Md md = name != null ? OpenSslDigests.byName(name, errors) : OpenSslDigests.byAlgo(algo);
        if (md == null && (name != null || algo != 0)) {
            host.warning(function + "(): Unknown digest algorithm");
            return null;
        }
        return md == null ? OpenSslDigests.Md.SHA256 : md;
    }

    /**
     * EVP_DigestSignInit / EVP_DigestVerifyInit's digest check and php_openssl_setup_rsa_padding: true when the
     * operation can go on; false after the errors (and warnings) PHP gives.
     */
    private static boolean setup(PhpHost host, OpenSslErrors errors, String function, Key key, OpenSslDigests.Md md,
                                 long padding) {
        switch (md.kind) {
            case JAVA, MD5_SHA1:
                break;
            case LEGACY:
                errors.push(OpenSslErrors.EVP_UNSUPPORTED);
                errors.push(OpenSslErrors.PROV_INVALID_DIGEST);
                return false;
            case XOF, NULL:
                errors.push(key.isRsa() ? OpenSslErrors.PROV_DIGEST_NOT_ALLOWED : OpenSslErrors.PROV_INVALID_DIGEST);
                return false;
            case FOREIGN:
                if (key.isRsa() && md != OpenSslDigests.Md.RIPEMD160 && md != OpenSslDigests.Md.SM3) {
                    errors.push(OpenSslErrors.PROV_DIGEST_NOT_ALLOWED);
                    return false;
                }
                throw OpenSslCiphers.unsupported(host, function + "() with digest " + md.display());
            default:
                throw OpenSslCiphers.unsupported(host, function + "() with digest " + md.display());
        }
        if (padding != 0) {
            if (!key.isRsa()) {
                host.warning(function + "(): Padding parameter is only supported for RSA keys");
                return false;
            }
            if (padding == 6) {
                throw OpenSslCiphers.unsupported(host, function + "() with OPENSSL_PKCS1_PSS_PADDING");
            }
            if (padding != 1) {
                host.warning(function + "(): Unknown padding type");
                return false;
            }
        }
        return true;
    }

    /** openssl_sign() once the key is known: the signature, or null for false. digest is from {@link #digestFor}. */
    public static byte[] sign(PhpHost host, OpenSslErrors errors, Key key, byte[] data, Object digest, long padding) {
        OpenSslDigests.Md md = (OpenSslDigests.Md) digest;
        if (!setup(host, errors, "openssl_sign", key, md, padding)) {
            errors.store();
            return null;
        }
        byte[] hash = md.digest(data);
        if (!key.isRsa()) {
            try {
                Signature signer = Signature.getInstance("NONEwithECDSA");
                signer.initSign(KeyFactory.getInstance("EC").generatePrivate(
                        new ECPrivateKeySpec(key.scalar, key.curve.params)));
                signer.update(hash);
                return signer.sign();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("ECDSA", e);
            }
        }
        int k = (key.n.bitLength() + 7) / 8;
        byte[] info = md.digestInfo(hash);
        if (info.length + 11 > k) {
            throw OpenSslCiphers.unsupported(host, "openssl_sign() with a digest too big for the RSA key");
        }
        byte[] em = new byte[k];
        em[1] = 1;
        java.util.Arrays.fill(em, 2, k - info.length - 1, (byte) 0xFF);
        System.arraycopy(info, 0, em, k - info.length, info.length);
        return OpenSslDer.unsigned(rsaPrivate(key, new BigInteger(1, em)), k);
    }

    /**
     * rsa_ossl_mod_exp: the CRT result, checked with the public exponent; a key whose CRT numbers are inconsistent
     * gets the plain d exponentiation instead, as OpenSSL falls back.
     */
    private static BigInteger rsaPrivate(Key key, BigInteger c) {
        BigInteger m1 = c.mod(key.p).modPow(key.dp, key.p);
        BigInteger m2 = c.mod(key.q).modPow(key.dq, key.q);
        BigInteger h = key.qinv.multiply(m1.subtract(m2)).mod(key.p);
        BigInteger m = m2.add(h.multiply(key.q));
        if (m.signum() >= 0 && m.compareTo(key.n) < 0 && m.modPow(key.e, key.n).equals(c.mod(key.n))) {
            return m;
        }
        return c.modPow(key.d, key.n);
    }

    /** openssl_verify() once digest and key are known: 1, 0, or -1 (errors queued as OpenSSL raises them). */
    public static long verify(PhpHost host, OpenSslErrors errors, Key key, byte[] data, byte[] signature,
                              Object digest, long padding) {
        OpenSslDigests.Md md = (OpenSslDigests.Md) digest;
        if (!setup(host, errors, "openssl_verify", key, md, padding)) {
            errors.store();
            return -1;
        }
        byte[] hash = md.digest(data);
        long result = key.isRsa() ? verifyRsa(errors, key, md.digestInfo(hash), signature)
                : verifyEcdsa(errors, key, hash, signature);
        if (result < 0) {
            // only EVP_DigestVerify's -1 is stored: a 0's errors wait in OpenSSL's queue
            errors.store();
        }
        return result;
    }

    /** ossl_rsa_verify with RSA_padding_check_PKCS1_type_1: each failure's errors, then the provider's RSA lib. */
    private static long verifyRsa(OpenSslErrors errors, Key key, byte[] expected, byte[] signature) {
        int k = (key.n.bitLength() + 7) / 8;
        String failure = null;
        if (signature.length != k) {
            failure = OpenSslErrors.RSA_WRONG_SIGNATURE_LENGTH;
        } else {
            BigInteger s = new BigInteger(1, signature);
            if (s.compareTo(key.n) >= 0) {
                failure = OpenSslErrors.RSA_DATA_TOO_LARGE_FOR_MODULUS;
            } else {
                byte[] em = OpenSslDer.unsigned(s.modPow(key.e, key.n), k);
                failure = padding(em, expected);
                if (failure == null) {
                    return 1;
                }
            }
        }
        errors.push(failure);
        if (!failure.equals(OpenSslErrors.RSA_WRONG_SIGNATURE_LENGTH) && !failure.equals(OpenSslErrors.RSA_BAD_SIGNATURE)
                && !failure.equals(OpenSslErrors.RSA_DATA_TOO_LARGE_FOR_MODULUS)) {
            errors.push(OpenSslErrors.RSA_PADDING_CHECK_FAILED);
        }
        errors.push(OpenSslErrors.PROV_RSA_LIB);
        return 0;
    }

    /** The padding check's error for an encoded message, the bad-signature error, or null when it verifies. */
    private static String padding(byte[] em, byte[] expected) {
        if (em[0] != 0) {
            return OpenSslErrors.RSA_INVALID_PADDING;
        }
        if (em[1] != 1) {
            return OpenSslErrors.RSA_BLOCK_TYPE_IS_NOT_01;
        }
        int j = em.length - 2;
        int at = 2;
        int i = 0;
        for (; i < j; i++, at++) {
            if (em[at] != (byte) 0xFF) {
                if (em[at] == 0) {
                    at++;
                    break;
                }
                return OpenSslErrors.RSA_BAD_FIXED_HEADER_DECRYPT;
            }
        }
        if (i == j) {
            return OpenSslErrors.RSA_NULL_BEFORE_BLOCK_MISSING;
        }
        if (i < 8) {
            return OpenSslErrors.RSA_BAD_PAD_BYTE_COUNT;
        }
        byte[] recovered = java.util.Arrays.copyOfRange(em, at, em.length);
        return java.util.Arrays.equals(recovered, expected) ? null : OpenSslErrors.RSA_BAD_SIGNATURE;
    }

    /**
     * ossl_ecdsa_verify: a signature that is not strict DER (d2i then i2d must give it back) is -1 with nothing
     * queued; r or s outside [1, n) is 0 with EC's bad signature; a wrong one 0 with EVP's provider failure.
     * An empty signature is 0 with the provider failure.
     */
    private static long verifyEcdsa(OpenSslErrors errors, Key key, byte[] hash, byte[] signature) {
        if (signature.length == 0) {
            errors.push(OpenSslErrors.EVP_PROVIDER_SIGNATURE_FAILURE);
            return 0;
        }
        OpenSslDer.Element top = OpenSslDer.parse(signature);
        OpenSslDer.Element[] parts = top == null || top.tag() != OpenSslDer.SEQUENCE ? null : top.children();
        if (parts == null || parts.length != 2) {
            return -1;
        }
        BigInteger r = parts[0].integer();
        BigInteger s = parts[1].integer();
        if (r == null || s == null || r.signum() < 0 || s.signum() < 0) {
            return -1;
        }
        BigInteger order = key.curve.params.getOrder();
        if (r.signum() == 0 || s.signum() == 0 || r.compareTo(order) >= 0 || s.compareTo(order) >= 0) {
            errors.push(OpenSslErrors.EC_BAD_SIGNATURE);
            return 0;
        }
        try {
            Signature verifier = Signature.getInstance("NONEwithECDSA");
            verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(
                    new ECPublicKeySpec(new ECPoint(key.x, key.y), key.curve.params)));
            verifier.update(hash);
            if (verifier.verify(signature)) {
                return 1;
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("ECDSA", e);
        }
        errors.push(OpenSslErrors.EVP_PROVIDER_SIGNATURE_FAILURE);
        return 0;
    }
}
