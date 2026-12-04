<?php
function show($label, $fn) {
    try {
        $v = $fn();
        if (is_bool($v)) {
            echo $label, ' ', $v ? 'true' : 'false', "\n";
        } elseif (is_int($v)) {
            echo $label, ' ', $v, "\n";
        } else {
            echo $label, ' ', $v, "\n";
        }
    } catch (Throwable $e) {
        echo $label, ' ', get_class($e), ': ', $e->getMessage(), "\n";
    }
}

$want = ['md5','sha1','sha224','sha256','sha384','sha512','sha512/224','sha512/256',
    'sha3-224','sha3-256','sha3-384','sha3-512','adler32','crc32','crc32b','crc32c',
    'fnv132','fnv1a32','fnv164','fnv1a64','xxh32','xxh64','xxh3','xxh128'];
$hmacWant = ['md5','sha1','sha224','sha256','sha384','sha512','sha512/224','sha512/256',
    'sha3-224','sha3-256','sha3-384','sha3-512'];
echo implode(',', array_values(array_intersect(hash_algos(), $want))), "\n";
echo implode(',', array_values(array_intersect(hash_hmac_algos(), $hmacWant))), "\n";
echo 'hmac-flag ', HASH_HMAC, "\n";

$h = hash_init('md5');
echo $h instanceof HashContext ? "instanceof yes\n" : "instanceof no\n";
$info = $h->__debugInfo();
echo 'algo ', $info['algo'], "\n";
show('new', function () { return new HashContext(); });

foreach (['md5','sha1','sha256','sha512','sha3-256','crc32b','adler32','crc32','crc32c','fnv1a64','xxh64','xxh3','xxh128'] as $algo) {
    $ctx = hash_init($algo);
    hash_update($ctx, 'hello');
    $copy = hash_copy($ctx);
    echo $algo, ' ', hash_final($ctx), ' ', bin2hex(hash_final($copy, true)), "\n";
}

$mid = hash_init('sha256');
echo 'empty-upd ', hash_update($mid, '') ? 'true' : 'false', "\n";
hash_update($mid, 'hel');
hash_update($mid, 'lo');
echo 'mid ', hash_final($mid), "\n";

$orig = hash_init('sha256');
hash_update($orig, 'hel');
$fork = hash_copy($orig);
$cloned = clone $orig;
hash_update($orig, 'LO');
hash_update($fork, 'lo');
hash_update($cloned, 'XX');
echo 'orig ', hash_final($orig), "\n";
echo 'fork ', hash_final($fork), "\n";
echo 'clone ', hash_final($cloned), "\n";

$mac = hash_init('sha256', HASH_HMAC, 'key');
hash_update($mac, 'data');
$macBin = hash_copy($mac);
echo 'hmac ', hash_final($mac), "\n";
echo 'hmacbin ', bin2hex(hash_final($macBin, true)), "\n";
echo 'oneshot ', hash('sha256', 'hello'), "\n";
echo 'oneshot-hmac ', hash_hmac('sha256', 'data', 'key'), "\n";
echo 'sha512224 ', hash('sha512/224', 'hello'), "\n";
echo 'opts ', hash('sha256', 'hello', false, ['foo' => 1]), "\n";
echo 'xxseed:', hash('xxh32', 'a', false, ['seed' => 'nope']), "\n";
echo 'xx0 ', hash('xxh32', 'a', false, ['seed' => 0]), "\n";
