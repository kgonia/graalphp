<?php
// ext/openssl (W5-7): ciphers, digests, the error queues, RSA and EC keys, openssl_sign / openssl_verify.
// PHP 8.5.13 + OpenSSL 3.5.9 output; no random bytes, generated keys or ECDSA signature bytes are printed.
$ec256_pkcs8 = <<<'PEM'
-----BEGIN PRIVATE KEY-----
MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgN5hxV1zy0qCKFfn0
HVVwcqLjsgkzpq1/7PzaoHFcwc2hRANCAAR3eHIfM8KnZUCw5ETf2Ygql14Btgcd
RHvtET5qOU26Wd7S050GjBo5yakqLOQv1WPtMMZWQXUFL+ACCBQXNqZs
-----END PRIVATE KEY-----
PEM;
$ec256_spki = <<<'PEM'
-----BEGIN PUBLIC KEY-----
MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEd3hyHzPCp2VAsORE39mIKpdeAbYH
HUR77RE+ajlNulne0tOdBowaOcmpKizkL9Vj7TDGVkF1BS/gAggUFzambA==
-----END PUBLIC KEY-----
PEM;
$ec256_trad = <<<'PEM'
-----BEGIN EC PRIVATE KEY-----
MHcCAQEEIDeYcVdc8tKgihX59B1VcHKi47IJM6atf+z82qBxXMHNoAoGCCqGSM49
AwEHoUQDQgAEd3hyHzPCp2VAsORE39mIKpdeAbYHHUR77RE+ajlNulne0tOdBowa
OcmpKizkL9Vj7TDGVkF1BS/gAggUFzambA==
-----END EC PRIVATE KEY-----
PEM;
$ec384_spki = <<<'PEM'
-----BEGIN PUBLIC KEY-----
MHYwEAYHKoZIzj0CAQYFK4EEACIDYgAEwV5wQS+0NbSrQi9OHMfiAAMOKp5s8xww
KL/sz62UZMKiYQbe0M9c9ngUEsuGpqD8VNBbhbzLy2xxQhyyYQ0wq6SojhoP6siA
0Zuw6CdmSJBItd7doMHahWfRc0h7TVhE
-----END PUBLIC KEY-----
PEM;
$ec384_trad = <<<'PEM'
-----BEGIN EC PRIVATE KEY-----
MIGkAgEBBDDzvVKpjrXDXoqsv4cneyG3OF5/NB6SyQfhhEvQc6+Lj3jRdKtWuYBO
M8WoHiX4ysWgBwYFK4EEACKhZANiAATBXnBBL7Q1tKtCL04cx+IAAw4qnmzzHDAo
v+zPrZRkwqJhBt7Qz1z2eBQSy4amoPxU0FuFvMvLbHFCHLJhDTCrpKiOGg/qyIDR
m7DoJ2ZIkEi13t2gwdqFZ9FzSHtNWEQ=
-----END EC PRIVATE KEY-----
PEM;
$rsa1024_pkcs1 = <<<'PEM'
-----BEGIN RSA PRIVATE KEY-----
MIICXgIBAAKBgQCq+wAUMD1lRpv0xoWJ0RHeA7xID2xqkvvcva5C/xmBW3kV4W1s
++KZxJCzit2wtjtGC9vcxDaVuDwoH/xJL+zejme8n59bvg4Bt2zkHLyn+bAM640G
sVBDaLKE/QJuZHvWTC1DzHidpogE+qaRnO/lxZHJIDQ62veK73uXFE9aGwIDAQAB
AoGBAIrwvPeq27lYz5LxX8LGakaHspC8N9XC63hNizZWJlvAAX2OWmWdql5aJVxB
FDVtYG1jZZ7Ys6Kmu/u/QjwW/dvoJjm/FCeua4sMS04vz4CTu54Amg9JHx7M3SO7
OnSsLLO/2QkWAdA9cwEjYzlPdvFnh5OR1Lq8y3nlekT8mHpBAkEA3kpzdtvmhihN
H5gBrIPUhM6WjkJB8lUWdSixbGsCuzKdmq3hq4E/oXtioXLrCITtrs2vLM4K33PA
f5ADeizbDQJBAMTooXd0PrbTAkZGWwVJoRo4Zwnrb++O9iH5WGOlOgV/D1TfhKqp
lGZTqzN0qCS9uMJ3XgK92DgXWhCbWJP0n8cCQQDJLTgyafHHmNGzti5No0HCr/Ux
6mUknD0m6x0nsfFW2ggo5RVH0kF0M+aflxF/NE6n1R6kvhS5BllBGWUMPWxBAkBr
KbvueepDr5T2UAXrW8X8siOJp4N02dYkaUJsgJiSMzNR2o+mHcJw6iorR9rWnBY4
Z6RXU6Cf7j2K+jB73U8zAkEA2EpfwZM1Ldm0rPDVC31y3RjYYJCF9r2dQ6mUetx+
4hyz/qFbmZHNIqRKuLIoZFDaSnUlRVeXwQ9Q5yd3FHMB6Q==
-----END RSA PRIVATE KEY-----
PEM;
$rsa1024_pkcs8 = <<<'PEM'
-----BEGIN PRIVATE KEY-----
MIICeAIBADANBgkqhkiG9w0BAQEFAASCAmIwggJeAgEAAoGBAKr7ABQwPWVGm/TG
hYnREd4DvEgPbGqS+9y9rkL/GYFbeRXhbWz74pnEkLOK3bC2O0YL29zENpW4PCgf
/Ekv7N6OZ7yfn1u+DgG3bOQcvKf5sAzrjQaxUENosoT9Am5ke9ZMLUPMeJ2miAT6
ppGc7+XFkckgNDra94rve5cUT1obAgMBAAECgYEAivC896rbuVjPkvFfwsZqRoey
kLw31cLreE2LNlYmW8ABfY5aZZ2qXlolXEEUNW1gbWNlntizoqa7+79CPBb92+gm
Ob8UJ65riwxLTi/PgJO7ngCaD0kfHszdI7s6dKwss7/ZCRYB0D1zASNjOU928WeH
k5HUurzLeeV6RPyYekECQQDeSnN22+aGKE0fmAGsg9SEzpaOQkHyVRZ1KLFsawK7
Mp2areGrgT+he2KhcusIhO2uza8szgrfc8B/kAN6LNsNAkEAxOihd3Q+ttMCRkZb
BUmhGjhnCetv7472IflYY6U6BX8PVN+EqqmUZlOrM3SoJL24wndeAr3YOBdaEJtY
k/SfxwJBAMktODJp8ceY0bO2Lk2jQcKv9THqZSScPSbrHSex8VbaCCjlFUfSQXQz
5p+XEX80TqfVHqS+FLkGWUEZZQw9bEECQGspu+556kOvlPZQBetbxfyyI4mng3TZ
1iRpQmyAmJIzM1Haj6YdwnDqKitH2tacFjhnpFdToJ/uPYr6MHvdTzMCQQDYSl/B
kzUt2bSs8NULfXLdGNhgkIX2vZ1DqZR63H7iHLP+oVuZkc0ipEq4sihkUNpKdSVF
V5fBD1DnJ3cUcwHp
-----END PRIVATE KEY-----
PEM;
$rsa1024_rsapub = <<<'PEM'
-----BEGIN RSA PUBLIC KEY-----
MIGJAoGBAKr7ABQwPWVGm/TGhYnREd4DvEgPbGqS+9y9rkL/GYFbeRXhbWz74pnE
kLOK3bC2O0YL29zENpW4PCgf/Ekv7N6OZ7yfn1u+DgG3bOQcvKf5sAzrjQaxUENo
soT9Am5ke9ZMLUPMeJ2miAT6ppGc7+XFkckgNDra94rve5cUT1obAgMBAAE=
-----END RSA PUBLIC KEY-----
PEM;
$rsa1024_spki = <<<'PEM'
-----BEGIN PUBLIC KEY-----
MIGfMA0GCSqGSIb3DQEBAQUAA4GNADCBiQKBgQCq+wAUMD1lRpv0xoWJ0RHeA7xI
D2xqkvvcva5C/xmBW3kV4W1s++KZxJCzit2wtjtGC9vcxDaVuDwoH/xJL+zejme8
n59bvg4Bt2zkHLyn+bAM640GsVBDaLKE/QJuZHvWTC1DzHidpogE+qaRnO/lxZHJ
IDQ62veK73uXFE9aGwIDAQAB
-----END PUBLIC KEY-----
PEM;

function errs() { $o = []; while (($e = openssl_error_string()) !== false) $o[] = $e; echo "  errs: ", json_encode($o), "\n"; }
function det($k) { $d = openssl_pkey_get_details($k); array_walk_recursive($d, function (&$v, $kk) { if (is_string($v) && $kk !== 'key' && $kk !== 'curve_name' && $kk !== 'curve_oid') $v = bin2hex($v); }); var_dump($d); }
foreach (['rsa1024_pkcs8', 'rsa1024_pkcs1', 'ec256_pkcs8', 'ec256_trad', 'ec384_trad'] as $n) {
  echo "== $n\n";
  $k = openssl_pkey_get_private($$n);
  var_dump($k); det($k);
  var_dump(openssl_pkey_export($k, $out), $out);
  var_dump(openssl_pkey_export($$n, $out2), $out2 === $out);
  var_dump(openssl_pkey_get_public($$n)); errs();
  $ok = openssl_sign("data to sign", $sig, $k, OPENSSL_ALGO_SHA256);
  var_dump($ok, str_starts_with($n, 'rsa') ? bin2hex($sig) : strlen($sig) > 0);
  $pub = openssl_pkey_get_public(openssl_pkey_get_details($k)['key']);
  var_dump(openssl_verify("data to sign", $sig, $pub, OPENSSL_ALGO_SHA256), openssl_verify("data to sign!", $sig, $pub, "sha256")); errs();
  var_dump(openssl_verify("data to sign", $sig, $pub)); errs();
  foreach ([0, 1, 2, 6, 8, 9, 'sha512', 'SHA3-256', 'md5-sha1', 'sha512-224'] as $a) {
    $ok = openssl_sign("abc", $s2, $$n, $a);
    var_dump($a, $ok, $ok ? openssl_verify("abc", $s2, $pub, $a) : null); errs();
  }
}
foreach (['rsa1024_spki', 'rsa1024_rsapub', 'ec256_spki', 'ec384_spki'] as $n) {
  echo "== $n\n";
  $k = openssl_pkey_get_public($$n); var_dump($k); det($k);
  var_dump(openssl_pkey_get_private($$n)); errs();
  var_dump(openssl_pkey_export($k, $o)); errs();
  var_dump(openssl_sign("x", $s, $k)); errs();
}
$priv = openssl_pkey_get_private($rsa1024_pkcs8); $pub = openssl_pkey_get_public($rsa1024_spki);
var_dump(openssl_pkey_get_public($priv), openssl_pkey_get_private($pub), openssl_pkey_get_private([$rsa1024_pkcs8, "pw"]), openssl_pkey_get_private(42), openssl_pkey_get_private("garbage")); errs();
try { openssl_pkey_get_private([$rsa1024_pkcs8]); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { openssl_pkey_get_details("x"); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
openssl_pkey_free($priv); openssl_free_key($pub);
try { new OpenSSLAsymmetricKey(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { new OpenSSLCertificate(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { clone $priv; } catch (Error $e) { echo $e->getMessage(), "\n"; }
// verify failures
$sig = ''; openssl_sign("m", $sig, $priv, "sha256");
var_dump(openssl_verify("m", substr($sig, 1), $pub, "sha256")); errs();
var_dump(openssl_verify("m", str_repeat("\xff", 128), $pub, "sha256")); errs();
var_dump(openssl_verify("m", str_repeat("\x01", 128), $pub, "sha256")); errs();
var_dump(openssl_verify("m", $sig, $pub, "sha1")); errs();
var_dump(openssl_verify("m", $sig, $pub, "md4")); errs();
var_dump(openssl_verify("m", $sig, $pub, "shake128")); errs();
var_dump(openssl_verify("m", $sig, $pub, "nope")); errs();
var_dump(openssl_verify("m", $sig, $pub, 77)); errs();
var_dump(openssl_verify("m", $sig, $pub, "sha256", 3)); errs();
var_dump(openssl_verify("m", $sig, $pub, "sha256", 1)); errs();
var_dump(openssl_sign("m", $x, $priv, "sha256", 5)); errs();
var_dump(openssl_sign("m", $x, $priv, "blake2b512")); errs();
var_dump(openssl_sign("m", $x, "nokey")); errs();
var_dump(openssl_verify("m", $sig, "nokey")); errs();
$ec = openssl_pkey_get_public($ec256_spki);
var_dump(openssl_verify("m", "", $ec, "sha256")); errs();
var_dump(openssl_verify("m", "\x30\x00", $ec, "sha256")); errs();
var_dump(openssl_verify("m", "\x30\x06\x02\x01\x00\x02\x01\x01", $ec, "sha256")); errs();
var_dump(openssl_verify("m", "\x30\x06\x02\x01\x01\x02\x01\x01", $ec, "sha256")); errs();
var_dump(openssl_verify("m", "\x30\x06\x02\x01\x01\x02\x01\x01", $ec, "sha256", 1)); errs();
var_dump(openssl_verify("m", "\x30\x06\x02\x01\x01\x02\x01\x01", $ec, "shake256")); errs();
// pkey_new
var_dump(openssl_pkey_new(['private_key_bits' => 100])); errs();
var_dump(openssl_pkey_new(['private_key_bits' => 400])); errs();
var_dump(openssl_pkey_new(['private_key_type' => OPENSSL_KEYTYPE_EC])); errs();
var_dump(openssl_pkey_new(['private_key_type' => OPENSSL_KEYTYPE_EC, 'curve_name' => 'nosuch'])); errs();
var_dump(openssl_pkey_new(['private_key_type' => 9])); errs();
var_dump(openssl_pkey_new(['encrypt_key_cipher' => 9])); errs();
$n = openssl_pkey_new(['private_key_type' => OPENSSL_KEYTYPE_EC, 'curve_name' => 'prime256v1']); errs();
$d = openssl_pkey_get_details($n); var_dump($d['bits'], $d['type'], $d['ec']['curve_name'], strlen($d['ec']['d']) <= 32);
openssl_sign("abc", $s, $n, OPENSSL_ALGO_SHA384); var_dump(openssl_verify("abc", $s, openssl_pkey_get_public($d['key']), OPENSSL_ALGO_SHA384));
$n = openssl_pkey_new(['private_key_bits' => 1024]); errs();
$d = openssl_pkey_get_details($n); var_dump($d['bits'], $d['type'], bin2hex($d['rsa']['e']));
var_dump(openssl_pkey_export($n, $pem), substr($pem, 0, 28)); var_dump(openssl_pkey_get_private($pem) instanceof OpenSSLAsymmetricKey); errs();
// digests
foreach (['md5', 'SHA256', 'sha-256', 'sha3-512', 'sha512/256', 'md5-sha1', 'null', 'md4', 'shake128', 'whirlpool', 'nope', "sha1\0junk", 'ssl3-md5', 'RSA-SHA256', '2.16.840.1.101.3.4.2.1'] as $a) { var_dump($a, openssl_digest("abc", $a)); errs(); }
var_dump(bin2hex(openssl_digest("abc", "sha1", true)));
var_dump(strlen(openssl_random_pseudo_bytes(10, $strong)), $strong);
try { openssl_random_pseudo_bytes(0, $strong2); } catch (ValueError $e) { echo $e->getMessage(), "\n"; var_dump($strong2); }
var_dump(openssl_error_string());

echo "=== ciphers
";
$k = "0123456789abcdef"; $iv = "fedcba9876543210";
foreach (['aes-128-cbc','AES-128-ECB','aes-192-cbc','aes-256-cbc','aes-128-ctr','aes-256-cfb','aes-128-cfb8','aes-128-ofb','des-ede3-cbc','des-ede-cbc','des-ede3','des-ede3-cfb','des-ede3-cfb8','des-ede3-ofb','des-ede-ecb','chacha20','null','aes128','AES256','id-aes128-GCM','2.16.840.1.101.3.4.1.2'] as $c) {
  $len = openssl_cipher_iv_length($c);
  $e = openssl_encrypt("hello world, this is a test!", $c, $k, 0, substr($iv . $iv, 0, (int)$len));
  var_dump($c, $len, openssl_cipher_key_length($c), $e, $e === false ? null : openssl_decrypt($e, $c, $k, 0, substr($iv.$iv, 0, (int)$len)));
  errs();
}
// iv warnings
var_dump(openssl_encrypt("x", "aes-128-cbc", $k));
var_dump(openssl_encrypt("x", "aes-128-cbc", $k, 0, "short"));
var_dump(openssl_encrypt("x", "aes-128-cbc", $k, 0, str_repeat("L", 20)));
var_dump(openssl_encrypt("x", "aes-128-ecb", $k, 0, "abc"));
errs();
// key
var_dump(openssl_encrypt("x", "aes-128-cbc", "short", 0, $iv));
var_dump(openssl_encrypt("x", "aes-128-cbc", "short", OPENSSL_DONT_ZERO_PAD_KEY, $iv));
errs();
var_dump(openssl_encrypt("x", "aes-128-cbc", str_repeat("k", 40), 0, $iv));
errs();
// padding
var_dump(openssl_encrypt("x", "aes-128-cbc", $k, OPENSSL_ZERO_PADDING, $iv)); errs();
var_dump(bin2hex(openssl_encrypt(str_repeat("x", 16), "aes-128-cbc", $k, OPENSSL_ZERO_PADDING|OPENSSL_RAW_DATA, $iv))); errs();
var_dump(openssl_decrypt("garbage", "aes-128-cbc", $k, 0, $iv)); errs();
var_dump(openssl_decrypt(str_repeat("A", 16), "aes-128-cbc", $k, OPENSSL_RAW_DATA, $iv)); errs();
var_dump(bin2hex(openssl_decrypt(str_repeat("A", 16), "aes-128-cbc", $k, OPENSSL_RAW_DATA|OPENSSL_ZERO_PADDING, $iv))); errs();
var_dump(openssl_decrypt("", "aes-128-cbc", $k, OPENSSL_RAW_DATA, $iv)); errs();
var_dump(openssl_decrypt("", "aes-128-ctr", $k, OPENSSL_RAW_DATA, $iv)); errs();
// gcm
$tag = "unchanged";
$c = openssl_encrypt("secret gcm", "aes-128-gcm", $k, 0, "123456789012", $tag, "aad");
var_dump($c, bin2hex($tag), openssl_decrypt($c, "aes-128-gcm", $k, 0, "123456789012", $tag, "aad"), openssl_decrypt($c, "aes-128-gcm", $k, 0, "123456789012", $tag, "bad"), openssl_decrypt($c, "aes-128-gcm", $k, 0, "123456789012", substr($tag, 0, 5), "aad"), openssl_decrypt($c, "aes-128-gcm", $k, 0, "123456789012"));
errs();
$c = openssl_encrypt("secret gcm", "aes-256-gcm", $k, OPENSSL_RAW_DATA, "1", $tag, "", 4); var_dump(bin2hex($c), bin2hex($tag));
var_dump(openssl_encrypt("secret gcm", "aes-256-gcm", $k, 0, "1", $tag, "", 17), $tag); errs();
var_dump(openssl_encrypt("secret gcm", "aes-256-gcm", $k, 0, "1")); errs();
var_dump(openssl_encrypt("secret gcm", "aes-256-gcm", $k, 0, "", $tag)); errs();
var_dump(openssl_decrypt("abc", "aes-256-gcm", $k, 0, "1", str_repeat("t", 17))); errs();
$c = openssl_encrypt("poly", "chacha20-poly1305", str_repeat("K", 32), 0, "123456789012", $tag, "a");
var_dump($c, bin2hex($tag), openssl_decrypt($c, "chacha20-poly1305", str_repeat("K", 32), 0, "123456789012", $tag, "a"), openssl_decrypt($c, "chacha20-poly1305", str_repeat("K", 32), 0, "123456789012"));
var_dump(openssl_encrypt("poly", "chacha20-poly1305", str_repeat("K", 32), 0, "1234", $tag)); errs();
var_dump(bin2hex(openssl_encrypt("hello chacha", "chacha20", str_repeat("K", 32), OPENSSL_RAW_DATA, "\xff\xff\xff\xff123456789012")));
var_dump(bin2hex(openssl_encrypt(str_repeat("a", 200), "chacha20", str_repeat("K", 32), OPENSSL_RAW_DATA, "\xfe\xff\xff\xff123456789012")));
$t = null; var_dump(openssl_encrypt("x", "aes-128-cbc", $k, 0, $iv, $t), $t);
var_dump(openssl_decrypt("x", "aes-128-cbc", $k, 0, $iv, "tag")); errs();
// legacy & unknown
var_dump(openssl_encrypt("x", "bf-cbc", $k), openssl_cipher_iv_length("bf-cbc"), openssl_encrypt("x", "nope", $k), openssl_cipher_iv_length("nope"), openssl_cipher_key_length("Nope")); errs();
try { openssl_decrypt("x", "", $k); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { openssl_cipher_iv_length(""); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { openssl_encrypt("x", "aes-128-gcm", $k, 0, "1", $tag, "", PHP_INT_MAX); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
var_dump(openssl_encrypt("x", "", $k)); errs();
var_dump(count(openssl_get_cipher_methods()), count(openssl_get_cipher_methods(true)), md5(implode(",", openssl_get_cipher_methods())), md5(implode(",", openssl_get_cipher_methods(true))));
var_dump(md5(implode(",", openssl_get_md_methods())), md5(implode(",", openssl_get_md_methods(true))), md5(implode(",", openssl_get_curve_names())));
var_dump(openssl_get_cert_locations());

echo "=== edges
";
function t($f) { try { var_dump($f()); } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; } errs(); }
$k = openssl_pkey_get_private($rsa1024_pkcs8);
t(fn() => $k == $k);
t(fn() => json_encode($k));
t(fn() => (array) $k);
t(fn() => var_export($k, true));
t(fn() => get_object_vars($k));
t(fn() => $k instanceof OpenSSLAsymmetricKey);
t(fn() => openssl_encrypt([], "aes-128-cbc", "k"));
t(fn() => openssl_encrypt("x", "aes-128-cbc", "k", "1", null));
t(fn() => openssl_encrypt("x", "aes-128-cbc\0junk", "0123456789abcdef", 0, "0123456789abcdef"));
t(fn() => openssl_decrypt("x", "aes-128-cbc", null));
t(fn() => openssl_sign("x", $s, $k, null));
t(fn() => openssl_sign("x", $s, $k, true) ? bin2hex($s) : false);
t(fn() => openssl_sign("x", $s, $k, 7.0) ? bin2hex($s) : false);
t(fn() => openssl_sign("x", $s, $k, 7.5) ? bin2hex($s) : false);
t(fn() => openssl_sign("x", $s, $k, []));
t(fn() => openssl_sign("x", $s, $k, "7"));
t(fn() => openssl_pkey_get_details(null));
t(fn() => openssl_pkey_new(['private_key_bits' => '1024', 'private_key_type' => 'x', 'digest_alg' => 'nope', 'private_key_type' => OPENSSL_KEYTYPE_EC, 'curve_name' => 'secp384r1'])->foo ?? 'ok');
t(fn() => openssl_pkey_new(['curve_name' => 'nosuch']));
t(fn() => openssl_pkey_new(['private_key_type' => OPENSSL_KEYTYPE_EC, 'curve_name' => 'prime256v1', 'encrypt_key' => false, 'encrypt_key_cipher' => 99]) instanceof OpenSSLAsymmetricKey);
t(fn() => openssl_pkey_new("x"));
t(fn() => openssl_pkey_export($k, $o, "pw", ['encrypt_key' => false]) ? substr($o, 0, 27) : false);
t(fn() => openssl_pkey_export($k, $o, null, "x"));
t(fn() => openssl_pkey_export(42, $o));
t(fn() => openssl_pkey_get_public(null));
t(fn() => openssl_digest("abc", "sha256", "yes"));
t(fn() => openssl_random_pseudo_bytes("3") !== '');
t(fn() => openssl_random_pseudo_bytes(PHP_INT_MAX));
t(fn() => openssl_cipher_iv_length(" aes-128-cbc"));
t(fn() => openssl_error_string(1));
t(fn() => openssl_encrypt());
for ($i = 0; $i < 20; $i++) @openssl_cipher_iv_length("nope$i");
errs();

echo "=== pem scanning
";
$ecparams = "-----BEGIN EC PARAMETERS-----\nBggqhkjOPQMBBw==\n-----END EC PARAMETERS-----\n";
$cases = [
 'pub<-rsapkcs1' => [true, $rsa1024_pkcs1],
 'pub<-ectrad' => [true, $ec256_trad],
 'pub<-pkcs1+spki' => [true, $rsa1024_pkcs1 . "\n" . $rsa1024_spki],
 'pub<-ectrad+ecspki' => [true, $ec256_trad . "\n" . $ec256_spki],
 'priv<-rsapub' => [false, $rsa1024_rsapub],
 'priv<-rsapub+pkcs8' => [false, $rsa1024_rsapub . "\n" . $rsa1024_pkcs8],
 'priv<-params+ectrad' => [false, $ecparams . $ec256_trad],
 'pub<-params+spki' => [true, $ecparams . $ec256_spki],
 'priv<-params' => [false, $ecparams],
 'pub<-params' => [true, $ecparams],
 'priv<-foo+pkcs8' => [false, "-----BEGIN FOO-----\nAAAA\n-----END FOO-----\n" . $rsa1024_pkcs8],
 'pub<-foo+spki' => [true, "-----BEGIN FOO-----\nAAAA\n-----END FOO-----\n" . $rsa1024_spki],
 'pub<-badb64foo+spki' => [true, "-----BEGIN FOO-----\n!!!!\n-----END FOO-----\n" . $rsa1024_spki],
 'pub<-spki-crlf' => [true, str_replace("\n", "\r\n", $rsa1024_spki)],
 'pub<-empty' => [true, ""],
];
foreach ($cases as $name => [$pub, $pem]) {
  echo "$name: ";
  $k = $pub ? openssl_pkey_get_public($pem) : openssl_pkey_get_private($pem);
  echo $k === false ? "false" : openssl_pkey_get_details($k)['bits'], "\n"; errs();
}

$trunc = substr($rsa1024_pkcs8, 0, 100) . "\n-----END PRIVATE KEY-----\n";
$cases2 = [
 'priv<-trunc+pkcs8' => [false, $trunc . $rsa1024_pkcs8],
 'priv<-junkder+pkcs8' => [false, "-----BEGIN PRIVATE KEY-----\nAAAA\n-----END PRIVATE KEY-----\n" . $rsa1024_pkcs8],
 'priv<-junkder-rsa+pkcs8' => [false, "-----BEGIN RSA PRIVATE KEY-----\nAAAA\n-----END RSA PRIVATE KEY-----\n" . $rsa1024_pkcs8],
 'pub<-junkder+spki' => [true, "-----BEGIN PUBLIC KEY-----\nAAAA\n-----END PUBLIC KEY-----\n" . $rsa1024_spki],
 'priv<-pkcs8+unterm' => [false, $rsa1024_pkcs8 . "\n-----BEGIN PRIVATE KEY-----\nAAAA\n"],
];
foreach ($cases2 as $name => [$pub, $pem]) {
  echo "$name: ";
  $k = $pub ? openssl_pkey_get_public($pem) : openssl_pkey_get_private($pem);
  echo $k === false ? "false" : openssl_pkey_get_details($k)['bits'], "\n"; errs();
}

echo "=== ecdsa
";
// ECDSA signatures made by PHP 8.5.13 (OpenSSL 3.5.9) verify; a changed message does not
$pubs = ['ec256_pkcs8' => $ec256_spki, 'ec384_trad' => $ec384_spki];
$known = <<<'SIGS'
ec256_pkcs8 sha1 0 3045022059ae4601ac4867e1d97a068330e833ec76b6488b203c3c41a7839022eae48d8002210094a758fc85318b33876b0ffa0ba833fd41c139c1b5592a94e93c1690d03f9857
ec256_pkcs8 sha1 1 30440220340148b3ba8d97e4aa8d11ed8bc90759e5609b792e9cf57f6c68bec7bd572f04022050a8be4ed44ec25421a8c7cd81f6a6f902b366ad87f18ad491b6b69d51b93266
ec256_pkcs8 sha1 2 3046022100ab173ad51cc6acc8c012be3398d05bc5ec3b3a24c491ecc4bc0e3783a62e516d022100be9bff96f6333754648618d4453a637e2fce57673b26b6e2fe7b44d12d0373ee
ec256_pkcs8 sha256 0 3044022035b570f5a6e44cc2ef9c4fd997aef2c9e4bc30d41861420c58e832382346c9550220693cd9aa92bdb149628542d3bf98041244af60dbe6af6f35f3f5f51b2a347674
ec256_pkcs8 sha256 1 304502204ba612143d230473f510256414fef1a05653d5b98361ebea78c1d8fe270700960221008b797ca99f24cb09ad6547d23cd4d6684f25b59aa5f67c0ee54391c572fd7603
ec256_pkcs8 sha256 2 3045022100e948a3a4ee702b064821ef15cf2edaffde8a5bfd86a988ae9858ddf91321b747022053dc8bc8f78cd7067af06e3abe5878743bd70ad2983f492d61c93e293b7395b0
ec256_pkcs8 sha512 0 3046022100a97d2fa432736b752295669d4f9d2b15b70b19ff2ba4d67b412470962d1b8679022100c3f83c8af9870dba5cba1b91391e18cde423418c2d73c27789d92292fcb9d3f0
ec256_pkcs8 sha512 1 304502204ccc8a555e5b5f96ceaf77711af189c2b58de1e7d5d8114c65b2409d590288a7022100cee3dcc733f5cb90e919cdabc5a078a39a396d0dba1cfd6c0022df336d788071
ec256_pkcs8 sha512 2 30460221009224538d95fbfc4f8e511d2514383c38592544237cfedf212f50a84a7f91985a022100cbb7bf8d4a05dad58b844d75d8493461d59d5e07393bbddab4402bacf3a0c15f
ec256_pkcs8 sha3-384 0 3044022052f72d1a18c2dac5deb488e528d8fa09d790d34ab75493b4361254b23ad637b702200a094c22bd365bfbc22b2132a69d7a08e7dd1e277b7391d278e5e1b9fdcbf323
ec256_pkcs8 sha3-384 1 304402206a79b8e71b9d3309c33d63184200e099ee1e9a83ba5b3d58527dbc80d46eb2a5022067fe170cfdecbf551386be506bb4868aadc410a180d1dc9cb3d8ac394271e4b9
ec256_pkcs8 sha3-384 2 304402200abb8301d428a29c295739b0fc99d4240ebe290d444a01496c3dee2e95635ba502205578310d38601ed4b96e2dfc740e34ca1e18d4471662c077c7125208c8fd1c1e
ec256_pkcs8 md5 0 3046022100bf2ea85b9b506249defe56fc627edd9fc45b40ba973abc4fd397e7a936e538c9022100814633c9433fe99a207021e1254cb675b8fe2109d1cff789c2809179ea8c27b0
ec256_pkcs8 md5 1 3045022100dd2a81c10a5c60cb89d61db3b0b3c1108bd0b94263e71372bd2cb55fe98532ed02207bd45880fa09da1ff781a31700a903cd8cb041330e7056a735981ffa7fbe5c8a
ec256_pkcs8 md5 2 3045022041c465c4305e03bb108cee9f94039fccdfcc18bdf29e88182459ba1d6d248f06022100ff1ae970b5159d9f22b379463b80f42d6dd2f58a1a81f4254ce5d6d82e3ab77c
ec256_pkcs8 md5-sha1 0 304402205e1d2660eb66eead7e09a99b89a067afb33ebe835308f5590dcd97064ed410e6022077df0c1de25a78da3eca1be900ddb8cd264b79a8d662a1a3a6754c9fec89cbe0
ec256_pkcs8 md5-sha1 1 304602210088e9769989fef22225a9296b0fa1cffc8c46e392f7ac64096975323eefeb51b3022100d36a085505689238c746d3c51f8eba1666456360e143fbcf6c08bf9986d6109e
ec256_pkcs8 md5-sha1 2 3046022100eec6054f707f1789c263d8772debe0da7ec8fa9f7baf74341c68f2cace2e7b99022100946ae41d9298f77136cdf67543fb4f8d0d968364056cca3a0e0abef3831e5901
ec256_pkcs8 sha224 0 3045022024c18706ec49a526193db59bbb11966b69dca097a3c9159058bcf34ef2ad347a0221009a668f55087421530faf7fe14b22110070d8f8973cb64f32982d2ee8f89de288
ec256_pkcs8 sha224 1 3046022100a2f4f47b9d4abd0cea5be8e11a38657885a976de870e0964c11b67084674de18022100f4b1818adedd8dfac10f7e69f2c536e587dba25d7d4474575c70629b2e023895
ec256_pkcs8 sha224 2 3045022100c26b624f1605541dc7483055e855bd58535b44540ef9a2e3ae10a383cf31c1bf02204726c764cb643402002647d3e7c101c3e9331b5c9dd7dfbc00bab4e34c4aead0
ec384_trad sha1 0 3065023100dd160d6ea88306f4655c91bf68721c718188a4a39c4e2a87a697bb2503e8f8e9f102320838cbd47d837ac5a9ef6893ce023027437bd49d88cdd7ab497543b8a5251f04c4668256f5911b3c11b41cb2136cda537104defb20d10afadbadf176abe231
ec384_trad sha1 1 3066023100b20b3510e9df228e6a03eec044e36c491087497816c8c9118cb95d589b753952773573c7c14437bb469a928ffd2d23a7023100cb86898f24862c16bb575217fb5565a73bc3554547607a6ab2b96e084855594201c3429ea962254ccb51214b7842acb8
ec384_trad sha1 2 3065023100fb709f5d5cb21fe9c0003eb42e209f30e82ef4eca6b1068f387a19a7d8518a73450a29af7cc142072ac41e881140809a0230741f4b40db0898cbe8d4775f2f77179e496a4123588f75968c97cdcb90464fe0b26c3a17b547c5512e1ea087493b6c53
ec384_trad sha256 0 3066023100bbec917deab2ea0eafcc5b5ea1d515095ff7c924b0448b8b1575298a151456a2b4a88c9eb1c939896512034df9bb8913023100d33a6d86adcc9658408fe22da65e166666378789c188b32caff68ce8425dad178aa71fe2863065b2914400b24d197c36
ec384_trad sha256 1 3064023032f4aaf1a136f60f2143c1372c2fc6714c9700b18906ee0f5130214ff8bd081db890e66e35088d02ecb7ffdac87eea6702300fa457b3e541289f4e5f08cc765b38ebab4a37b2be37e148d228f47d544fc9ff89f13d3f80c21b2fa25864ac61dae784
ec384_trad sha256 2 306402301614836e9ddb4b9a69161c75387ab320c20cfb7c1100c69f21d33b37fea7efc065f005d28fe259874994c4bf3410c11c02303c2025a5d047b30501c400be55ff8391d77d5ece3c280a935fe5726ad1ab241fbbeb9722c77f04c21dc9f6cb6b15430d
ec384_trad sha512 0 3065023002727a04647a8c15f63e82f54cb355bec842414021c9cf0c7e88098245ae979ed4f53196a30e3f2fc87d0563953c91a3023100c7da77bb27462fb22ace2dd459406de3cca2333aece4462d7abdb8489ef8f642fe17189844ee7ad21002802f6349b69a
ec384_trad sha512 1 3065023100fbbe81c0cb10130e0ec11a3fd3a66e6430a4b34dbd6e74c48db80ac032c0b92ee696a839fe331d7701dc315dfda9eebc023025ef4993583abb3caafa2abb2f6a9e680ec436603caf96c4165447d27cfa259ee98c25fec03f968a07e1ad51cc76f043
ec384_trad sha512 2 3065023061ba30a494490adef180859933c02af9a369099dcf4dde40aff06b2fbe811141afd55b56150213e55601fa9fce29c7b60231008b80a916e1dcbdcf6a2ab7540e54d8887dde41000b9340be0cae48c3aebcb183173e3d2a5a37b8fcccfbd5a6eff6cdc2
ec384_trad sha3-384 0 3066023100825852880ca0804cdf978ebebfafc42d1cd38c3e243edd5f9536f4963262ae2cdbfe8c36449d86fcc7adb1f216392b28023100e1a77f7a3bee25f32220ff53471d84219edcce5b6342151cbe57198017252d7956ed2abd106e11024120a5f4de9949f7
ec384_trad sha3-384 1 306502300791a88e3622e60b7e69d96068328d117c6e4803ad7df8fa6875d522bc8eeaa2108303e139abbe981c1367c965b0e659023100e4b85c3ab10c3186769828cdaac61d01cdf0c42ceafe33aae85e12d26bf9781479ad9fb32a86c78f20aeda1f0e972433
ec384_trad sha3-384 2 306402307714d59812d63dc162e391061b8df641d40348b4c328719512bf70d26234b01247603871b64d7a0d56cd2ed970a97f4d0230592a550ec4615e0bd1ef1629a62c53116686bd18b398e30ee13959d492c01ae3252bd02374d0e2d422ab4a3e7956d0e6
ec384_trad md5 0 3065023100e5601c990fd4ab2b916d3e8c04866929efe89ae68abab7bb802811b2acbe404ccc671af9a533a572eb1af4a19f227b9102300acaf50e9cd536275e68aaf06c23e079f0d06e3eadb7ebce59ff8a27cd3a62f66d50059eb06c5d740ed746aac418c491
ec384_trad md5 1 3066023100b6187673982fa6da44aa19c7101d525c55c53ed4271f95bf5db6122b9e1e076c9a93ed9ceee19b74f99c3ee01e7dda01023100c51f5b7427b5247b0f2bdad58235bdca8003f37c5b507bf0817879dd02ebf5ac8eafad2d9028999a41988d139c9b9d22
ec384_trad md5 2 3065023005f6aec0c7ec862ce5d00ebb07224df2a953c938f5fddcfcbb72fbaf3361c22845c7733fe7f8884025a4ee6e08580c850231008b2ba8e3d8e9defceca135a57966d26064d882806cc354994ed3c125418a198eabb0b567113346a375663b156e991a46
ec384_trad md5-sha1 0 30650230170f6a47ec3577f0413437632539f84da2fe9208f4a451681b4d82a25299cab542a63b6822275732e438eaf49bd4fa5e023100c60cb5c2463a6e573bb00c4b40f1ea7ca6d22e0c5dd8559f98ffe684303087a55639f41f7b7e86305c782c9ab19ac3f0
ec384_trad md5-sha1 1 3065023015f0f601bf37d8522a025318f2d871dea306f91b37883ba1dc5cff36a7719076158d343c15d3dd3f18de6982fd130dc8023100b26f3f11d0955682a0828f8d631258948ffd91c28b1bda7da180c519dc179d276baa65884a0712894e9a2e60f9697117
ec384_trad md5-sha1 2 306502305a002190cdb0efe9c8be165478eb6be4e76ffd56c02f0944ce0deb57971844b4b97631f9456991f62fbe24aeae2d47f3023100f46e4cb9b8055557829434327e0ce1b7deeeb22e4531d427096f711cb0ceba70dc3f7b736d8d0ebb677bea584da3e5f0
ec384_trad sha224 0 3065023100e20788809121dad0e8227b6896b035e5dca689e10575cbb53232426d0481d53604815b46b4bb1fea47b5954d1a70945302306651e4227e88af2a0d99f446c5dea30b7f291ad50858554e3d17bc4c25d553c2088f19767362e3f417371fdd168ee907
ec384_trad sha224 1 3066023100e4c8b0b72155df3efd5c52135c19c36e80dab18a6b637e95bbd11160b5ae985912695f3a6939e396293a5452f31c334602310094fb1a5c8560214af08f5b3b1ee3a7dcf6eebaec0a86be7edde125a501dc326b40b5e4fb1830d89d32f22a778ff9d408
ec384_trad sha224 2 3066023100fc1b283aa208a400c7b7d61e18de1f701365d302904ab519d0cbe5ff66e25b0053463a5306f9234af314a8b5c4320059023100e3090598c67d4bfcb1a9607bcbab3f2c1afaaa509e78bc870802fb351094472194b3080587c76f1ea3a08b1da6f611f8
SIGS;
foreach (explode("
", $known) as $line) { [$n, $a, $i, $hex] = explode(' ', $line);
  echo "$n $a $i: ", openssl_verify("msg $i", hex2bin($hex), $pubs[$n], $a), openssl_verify("msg x", hex2bin($hex), $pubs[$n], $a), "
"; }
errs();
echo "=== stored and pending errors
";
$priv = openssl_pkey_get_private($rsa1024_pkcs8); $ecpriv = openssl_pkey_get_private($ec256_pkcs8);
openssl_sign("m", $rsasig, $priv, "sha256");
$ops = [
 'unknown cipher' => fn() => @openssl_encrypt("x", "nope", "k"),
 'legacy cipher' => fn() => @openssl_encrypt("x", "bf-cbc", "k", 0, "12345678"),
 'iv len' => fn() => openssl_cipher_iv_length("nope2"),
 'aead iv' => fn() => @openssl_encrypt("x", "aes-128-gcm", "k", 0, "", $t),
 'tag get' => fn() => @openssl_encrypt("x", "aes-128-gcm", "k", 0, "1", $t, "", 0),
 'tag set' => fn() => @openssl_decrypt("x", "aes-128-gcm", "k", 0, "1", str_repeat("t", 17)),
 'dont pad key' => fn() => @openssl_encrypt("x", "aes-128-cbc", "k", 4, "1234567890123456"),
 'long key' => fn() => openssl_encrypt("x", "aes-128-cbc", str_repeat("k", 20), 0, "1234567890123456"),
 'final block' => fn() => openssl_encrypt("x", "aes-128-cbc", "k", 2, "1234567890123456"),
 'bad decrypt' => fn() => openssl_decrypt(str_repeat("A", 16), "aes-128-cbc", "k", 1, "1234567890123456"),
 'gcm no tag' => fn() => openssl_decrypt("abc", "aes-128-gcm", "k", 0, "1"),
 'unknown md' => fn() => @openssl_digest("x", "nope"),
 'md4' => fn() => openssl_digest("x", "md4"),
 'shake' => fn() => openssl_digest("x", "shake128"),
 'pkey_new small' => fn() => openssl_pkey_new(['private_key_bits' => 400]),
 'pkey_new bad digest' => fn() => @openssl_pkey_new(['digest_alg' => 'nope', 'curve_name' => 'nosuch']),
 'pkey_new null digest' => fn() => @openssl_pkey_new(['digest_alg' => 'null', 'curve_name' => 'nosuch']),
 'priv decode fail' => fn() => openssl_pkey_get_private("garbage"),
 'pub decode fail' => fn() => openssl_pkey_get_public("garbage"),
 'sign unknown md' => fn() => @openssl_sign("m", $s, $priv, "nope"),
 'sign md4' => fn() => openssl_sign("m", $s, $priv, "md4"),
 'sign pad' => fn() => @openssl_sign("m", $s, $priv, "sha256", 5),
 'verify rsa bad' => fn() => openssl_verify("x", $rsasig, $rsa1024_spki, "sha256"),
 'verify rsa len' => fn() => openssl_verify("x", "abc", $rsa1024_spki, "sha256"),
 'verify md4' => fn() => openssl_verify("x", "abc", $rsa1024_spki, "md4"),
 'verify ec empty' => fn() => openssl_verify("x", "", $ec256_spki, "sha256"),
 'verify ec r0' => fn() => openssl_verify("x", "\x30\x06\x02\x01\x00\x02\x01\x01", $ec256_spki, "sha256"),
 'verify ec bad' => fn() => openssl_verify("x", "\x30\x06\x02\x01\x01\x02\x01\x01", $ec256_spki, "sha256"),
 'verify ec der' => fn() => openssl_verify("x", "\x30\x00", $ec256_spki, "sha256"),
];
foreach ($ops as $name => $op) {
  echo "$name: "; var_dump($op());
  echo " then pub load: "; var_dump(openssl_pkey_get_public($ec256_spki) !== false); errs();
  // pending, then a storing op, then a discard
  $op(); openssl_digest("x", "shake128"); openssl_pkey_get_public($ec256_spki); errs();
}

