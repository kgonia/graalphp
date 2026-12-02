<?php
// ext/curl when the output handler a "resource has gone away" warning goes through throws (W3-3b Slice 3
// re-review): php-src's _php_curl_verify_handlers returns nothing and its callers carry on with the exception
// pending (curl_exec performs, curl_multi_add_handle adds, curl_multi_exec performs and assigns $still_running), a
// later warning is shown past the failed handler, and the exception is raised at the end. curl_multi_exec holds the
// handles it verifies: a handler that removes one and drops its last reference frees nothing the walk still reads.
function file_url($path) { return 'file://' . (DIRECTORY_SEPARATOR === chr(92) ? '/' . strtr($path, chr(92), '/') : $path); }
function thrower($buffer) {
    global $calls;
    $calls++;
    if (str_contains($buffer, 'gone away')) {
        throw new Exception('handler');
    }
    return $buffer;
}
$src = tempnam(sys_get_temp_dir(), 's');
file_put_contents($src, "BODY\n");

echo "-- curl_exec\n";
$a = fopen('php://memory', 'w+');
$b = fopen('php://memory', 'w+');
$ch = curl_init(file_url($src));
var_dump(curl_setopt($ch, CURLOPT_FILE, $a), curl_setopt($ch, CURLOPT_WRITEHEADER, $b));
fclose($a);
fclose($b);
$calls = 0;
ob_start('thrower', 1);
$m = 'none';
$r = 'unset';
try {
    $r = curl_exec($ch);
} catch (Exception $e) {
    $m = $e->getMessage();
}
ob_end_flush();
echo "|caught: $m\n";
var_dump($r, $calls, curl_errno($ch));

echo "-- curl_multi_add_handle\n";
$mh = curl_multi_init();
$f = fopen('php://memory', 'w+');
$c = curl_init(file_url($src));
curl_setopt($c, CURLOPT_FILE, $f);
fclose($f);
ob_start('thrower', 1);
$m = 'none';
$r = 'unset';
try {
    $r = curl_multi_add_handle($mh, $c);
} catch (Exception $e) {
    $m = $e->getMessage();
}
ob_end_flush();
echo "|caught: $m\n";
var_dump($r, count(curl_multi_get_handles($mh)));
unset($mh, $c, $f);

echo "-- curl_multi_exec\n";
$mh = curl_multi_init();
$f1 = fopen('php://memory', 'w+');
$f2 = fopen('php://memory', 'w+');
$c1 = curl_init(file_url($src));
$c2 = curl_init(file_url($src));
curl_setopt($c1, CURLOPT_FILE, $f1);
curl_setopt($c2, CURLOPT_FILE, $f2);
curl_multi_add_handle($mh, $c1);
curl_multi_add_handle($mh, $c2);
fclose($f1);
fclose($f2);
ob_start('thrower', 1);
$m = 'none';
$running = 'unset';
try {
    do {
        curl_multi_exec($mh, $running);
    } while ($running > 0 && $m === 'none');
} catch (Exception $e) {
    $m = $e->getMessage();
}
ob_end_flush();
echo "|caught: $m\n";
var_dump(is_int($running));

echo "-- curl_multi_close\n";
$g1 = fopen('php://memory', 'w+');
$g2 = fopen('php://memory', 'w+');
curl_setopt($c1, CURLOPT_FILE, $g1);
curl_setopt($c2, CURLOPT_FILE, $g2);
fclose($g1);
fclose($g2);
ob_start('thrower', 1);
$m = 'none';
try {
    curl_multi_close($mh);
} catch (Exception $e) {
    $m = $e->getMessage();
}
ob_end_flush();
echo "|caught: $m\n";
var_dump(count(curl_multi_get_handles($mh)));
unset($mh, $c1, $c2);

echo "-- curl_multi_exec, a handler drops a handle\n";
$mh = curl_multi_init();
$gone = fopen('php://memory', 'w+');
$first = curl_init(file_url($src));
curl_setopt($first, CURLOPT_FILE, $gone);
curl_setopt($first, CURLOPT_RETURNTRANSFER, true);
$second = curl_init(file_url($src));
curl_setopt($second, CURLOPT_RETURNTRANSFER, true);
curl_multi_add_handle($mh, $first);
curl_multi_add_handle($mh, $second);
fclose($gone);
ob_start(function ($buffer) {
    global $mh, $second;
    if (str_contains($buffer, 'gone away') && $second) {
        curl_multi_remove_handle($mh, $second);
        $second = null;
    }
    return $buffer;
}, 1);
do {
    $code = curl_multi_exec($mh, $running);
} while ($running > 0);
ob_end_flush();
echo "\n|exec: $code\n";
var_dump(count(curl_multi_get_handles($mh)), $second);
unset($mh, $first);
unlink($src);
echo "done\n";
