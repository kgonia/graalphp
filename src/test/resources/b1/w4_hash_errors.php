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

$done = hash_init('md5');
hash_update($done, 'a');
hash_final($done);
show('final2', function () use ($done) { return hash_final($done); });
show('upd2', function () use ($done) { return hash_update($done, 'b'); });
show('copy2', function () use ($done) { return hash_copy($done); });
show('file2', function () use ($done) { return hash_update_file($done, 'w4hash.bin'); });
$closed = fopen('php://memory', 'w+');
fclose($closed);
show('stream2', function () use ($done, $closed) { return hash_update_stream($done, $closed); });
show('streamtype', function () use ($done) { return hash_update_stream($done, 'x'); });
show('clone2', function () use ($done) { return clone $done; });
show('serfin', function () use ($done) { return serialize($done); });
show('serhmac', function () { return serialize(hash_init('md5', HASH_HMAC, 'k')); });
show('bad', function () { return hash_init('no-such'); });
show('hmaccrc', function () { return hash_init('crc32b', HASH_HMAC, 'k'); });
show('emptykey', function () { return hash_init('md5', HASH_HMAC, ''); });
show('pbk0', function () { return hash_pbkdf2('sha256', 'p', 's', 0); });
show('pbklen', function () { return hash_pbkdf2('sha256', 'p', 's', 1, -1); });
show('pbkbad', function () { return hash_pbkdf2('crc32', 'p', 's', 1); });
show('hkempty', function () { return hash_hkdf('sha256', ''); });
show('hkneg', function () { return hash_hkdf('sha256', 'k', -1); });
show('hkhuge', function () { return hash_hkdf('sha256', 'k', 8161); });
show('miss', function () { return hash_file('sha256', 'w4hash-missing.bin'); });
show('missalgo', function () { return hash_file('no-such', 'w4hash-missing.bin'); });
