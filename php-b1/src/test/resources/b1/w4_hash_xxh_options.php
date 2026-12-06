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
function data($n) {
    $s = '';
    for ($i = 0; $i < $n; $i++) {
        $s .= chr(($i * 37 + 11) & 0xFF);
    }
    return $s;
}

foreach ([0, 1, 3, 4, 8, 16, 17, 128, 129, 240, 241, 1024] as $n) {
    $bytes = str_repeat('a', $n);
    foreach ([1, -1] as $seed) {
        echo "xxh3.$n.$seed ", hash('xxh3', $bytes, false, ['seed' => $seed]), "\n";
        echo "xxh128.$n.$seed ", hash('xxh128', $bytes, false, ['seed' => $seed]), "\n";
    }
}

echo 'abc3 ', hash('xxh3', 'abc', false, ['seed' => 3]), "\n";
echo 'abc128 ', hash('xxh128', 'abc', false, ['seed' => 3]), "\n";

$s136 = data(136);
$s200 = data(200);
foreach (['xxh3', 'xxh128'] as $algo) {
    foreach ([0, 16, 17, 240, 241, 1024] as $n) {
        echo "$algo.s136.$n ", hash($algo, data($n), false, ['secret' => $s136]), "\n";
        echo "$algo.s200.$n ", hash($algo, data($n), false, ['secret' => $s200]), "\n";
    }
    echo "$algo.big\n";
    echo hash($algo, 'abc', false, ['secret' => data(300)]), "\n";
    show("$algo.short", function () use ($algo) { return hash($algo, 'abc', false, ['secret' => data(135)]); });
    show("$algo.both", function () use ($algo, $s200) {
        return hash($algo, 'abc', false, ['secret' => $s200, 'seed' => 1]);
    });
    show("$algo.nonstr", function () use ($algo) { return hash($algo, 'abc', false, ['secret' => 123]); });
}

$ctx = hash_init('xxh3', 0, '', ['secret' => $s136]);
hash_update($ctx, 'ab');
$copy = hash_copy($ctx);
$cloned = clone $ctx;
hash_update($ctx, 'c');
hash_update($copy, 'c');
hash_update($cloned, 'c');
echo 'stream ', hash_final($ctx), "\n";
echo 'copy ', hash_final($copy), "\n";
echo 'clone ', hash_final($cloned), "\n";
echo 'oneshot ', hash('xxh3', 'abc', false, ['secret' => $s136]), "\n";

$long = hash_init('xxh3', 0, '', ['secret' => $s200]);
$longBytes = data(200) . data(100);
hash_update($long, data(200));
hash_update($long, data(100));
$longCopy = hash_copy($long);
echo 'long ', hash_final($long), "\n";
echo 'longcopy ', hash_final($longCopy), "\n";
echo 'longone ', hash('xxh3', $longBytes, false, ['secret' => $s200]), "\n";

$seeded = hash_init('xxh128', 0, '', ['seed' => 9]);
hash_update($seeded, str_repeat('b', 100));
hash_update($seeded, str_repeat('b', 200));
$seedCopy = hash_copy($seeded);
echo 'seedstream ', hash_final($seeded), "\n";
echo 'seedcopy ', hash_final($seedCopy), "\n";
echo 'seedone ', hash('xxh128', str_repeat('b', 300), false, ['seed' => 9]), "\n";

file_put_contents('w4xxh.bin', data(241));
echo 'file3 ', hash_file('xxh3', 'w4xxh.bin', false, ['seed' => 4]), "\n";
echo 'filesec ', hash_file('xxh128', 'w4xxh.bin', false, ['secret' => $s200]), "\n";
unlink('w4xxh.bin');

foreach (['xxh32', 'xxh64', 'xxh3', 'xxh128'] as $algo) {
    echo "$algo.badseed\n";
    echo hash($algo, 'a', false, ['seed' => 'nope']), "\n";
}

show('ser3', function () { return serialize(hash_init('xxh3')); });
show('ser128', function () { return serialize(hash_init('xxh128')); });
show('unbad', function () {
    return unserialize('O:11:"HashContext":3:{i:0;s:4:"nope";i:1;s:0:"";i:2;i:0;}');
});

$live = hash_init('md5');
hash_update($live, 'x');
show('reinit', function () use ($live) { $live->__unserialize(['md5', '', 0]); return 'called'; });
echo 'after ', hash_final($live), "\n";

show('nulhmac', function () { return hash_hmac_file('md5', "a\0b", 'k'); });
show('nulupd', function () { $h = hash_init('md5'); return hash_update_file($h, "a\0b"); });
show('nulfile', function () { return hash_file('md5', "a\0b"); });
