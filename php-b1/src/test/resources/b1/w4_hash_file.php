<?php
file_put_contents('w4hash.bin', 'hello-file');
echo 'file ', hash_file('sha256', 'w4hash.bin'), "\n";
echo 'filebin ', bin2hex(hash_file('md5', 'w4hash.bin', true)), "\n";
echo 'hmacfile ', hash_hmac_file('sha1', 'w4hash.bin', 'key'), "\n";
$uf = hash_init('sha256');
echo 'ufile ', hash_update_file($uf, 'w4hash.bin') ? 'true' : 'false', ' ', hash_final($uf), "\n";
$part = hash_init('sha256');
$in = fopen('w4hash.bin', 'rb');
echo 'upart ', hash_update_stream($part, $in, 3), "\n";
echo 'urest ', hash_update_stream($part, $in), ' ', hash_final($part), "\n";
fclose($in);
unlink('w4hash.bin');

$mem = fopen('php://memory', 'w+');
fwrite($mem, 'hello');
rewind($mem);
$us = hash_init('sha256');
echo 'umem ', hash_update_stream($us, $mem), ' ', hash_final($us), "\n";
fclose($mem);

echo 'pbk ', hash_pbkdf2('sha256', 'password', 'salt', 1, 32), "\n";
echo 'pbk2 ', hash_pbkdf2('sha256', 'password', 'salt', 2, 64), "\n";
echo 'pbk5 ', hash_pbkdf2('sha256', 'password', 'salt', 1, 5), "\n";
echo 'pbkbin ', bin2hex(hash_pbkdf2('sha256', 'password', 'salt', 4096, 32, true)), "\n";
$ikm = str_repeat("\x0b", 22);
$salt = hex2bin('000102030405060708090a0b0c');
$info = hex2bin('f0f1f2f3f4f5f6f7f8f9');
echo 'hkdf ', bin2hex(hash_hkdf('sha256', $ikm, 42, $info, $salt)), "\n";

echo hash_equals('abc', 'abc') ? "eq yes\n" : "eq no\n";
echo hash_equals('abc', 'abd') ? "eq yes\n" : "eq no\n";
echo hash_equals('abc', 'ab') ? "eq yes\n" : "eq no\n";

$live = hash_init('md5');
hash_update($live, 'ab');
$restored = unserialize(serialize($live));
hash_update($restored, 'c');
echo 'round ', hash_final($restored), "\n";
hash_update($live, 'c');
echo 'live ', hash_final($live), "\n";
