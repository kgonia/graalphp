<?php
// W3-3b files: plain-file and php:// streams (fopen modes, reads, writes, seeks, locks, meta data), in a unique
// directory under sys_get_temp_dir(); only relative names are printed.
$home = getcwd();
$dir = tempnam(sys_get_temp_dir(), 'w3b');
unlink($dir);
mkdir($dir);
chdir($dir);

echo "--- w, r, a, x, c\n";
$h = fopen('a.txt', 'w');
var_dump(fwrite($h, "line one\nline two\n"), fwrite($h, "abc", 2), fwrite($h, "xyz", 0), fputs($h, "\nend"));
var_dump(ftell($h), fclose($h));
$h = fopen('a.txt', 'r');
var_dump(fgets($h), fgets($h, 5), fgets($h), fgetc($h), fgetc($h), fread($h, 100), feof($h), fgets($h), fgetc($h));
var_dump(fseek($h, 5), ftell($h), fread($h, 3), fseek($h, -3, SEEK_END), fread($h, 10), fseek($h, 2, SEEK_CUR),
    ftell($h), fseek($h, -100, SEEK_CUR), rewind($h), ftell($h), feof($h));
var_dump(fwrite($h, "no"));
fclose($h);
$h = fopen('a.txt', 'a+');
var_dump(fwrite($h, "|more"), ftell($h));
rewind($h);
var_dump(fread($h, 4), fwrite($h, "|tail"));
rewind($h);
var_dump(stream_get_contents($h));
fclose($h);
var_dump(fopen('a.txt', 'x'));
$h = fopen('b.txt', 'x+');
var_dump(fwrite($h, "new"), rewind($h), fread($h, 10));
fclose($h);
$h = fopen('b.txt', 'c+');
var_dump(fread($h, 10), fwrite($h, "NE"), ftruncate($h, 2), stream_get_contents($h, -1, 0), ftruncate($h, 5));
rewind($h);
var_dump(bin2hex(fread($h, 10)));
fclose($h);
$h = fopen('b.txt', 'rb+');
var_dump(fwrite($h, "Z"), fread($h, 1), fstat($h)['size'], fstat($h)['mode'] & 0170000, fflush($h));
fclose($h);
var_dump(file_get_contents('b.txt') === "ZE\0\0\0");

echo "--- stream_get_contents, fpassthru, meta data\n";
$h = fopen('a.txt', 'r');
var_dump(stream_get_contents($h, 4), stream_get_contents($h, 4, 9), stream_get_contents($h, null, 0) === file_get_contents('a.txt'));
rewind($h);
var_dump(fpassthru($h));
echo "\n";
$meta = stream_get_meta_data($h);
var_dump($meta);
var_dump(stream_set_blocking($h, false), stream_set_timeout($h, 1), stream_is_local($h), stream_is_local('a.txt'));
fclose($h);

echo "--- php://memory, php://temp\n";
$m = fopen('php://memory', 'w+');
var_dump(fwrite($m, "0123456789"), ftell($m), fseek($m, 20), ftell($m), fwrite($m, "!"), rewind($m));
var_dump(bin2hex(stream_get_contents($m)), feof($m), ftruncate($m, 3), stream_get_contents($m, -1, 0));
var_dump(stream_get_meta_data($m));
var_dump(fstat($m)['size'], fstat($m)['mode']);
fclose($m);
$t = fopen('php://temp', 'r+');
fwrite($t, "temp data\nsecond\n");
rewind($t);
var_dump(fgets($t), stream_get_meta_data($t), fstat($t)['size']);
fclose($t);
$r = fopen('php://memory', 'r');
var_dump(fwrite($r, "x"), fread($r, 1), stream_get_meta_data($r)['mode']);
fclose($r);

echo "--- php://output and the output buffers\n";
ob_start();
$o = fopen('php://output', 'w');
var_dump(fwrite($o, "into the buffer\n"));
fprintf($o, "%s=%05.1f\n", "pi", 3.14159);
$captured = ob_get_clean();
var_dump($captured, fread($o, 10), stream_get_meta_data($o)['stream_type']);
fwrite($o, "straight out\n");
fclose($o);
$s = fopen('php://stdout', 'w');
echo "echo first, ";
var_dump(fwrite($s, "then stdout\n"));
fclose($s);

echo "--- fprintf, vfprintf, readfile, fpassthru to the output\n";
$h = fopen('p.txt', 'w+');
var_dump(fprintf($h, "%d-%s|", 42, "x"), vfprintf($h, "[%'*6s]", ["ab"]), fprintf($h, ""));
rewind($h);
var_dump(stream_get_contents($h));
fclose($h);
var_dump(readfile('p.txt'));
echo "\n";

echo "--- flock\n";
$f = fopen('lock.txt', 'c');
$g = fopen('lock.txt', 'c');
var_dump(flock($f, LOCK_SH), flock($g, LOCK_SH), flock($g, LOCK_EX | LOCK_NB, $wb), $wb);
var_dump(flock($f, LOCK_UN), flock($g, LOCK_EX | LOCK_NB, $wb), $wb, flock($f, LOCK_SH | LOCK_NB, $wb), $wb);
fclose($g);
var_dump(flock($f, LOCK_EX | LOCK_NB), flock($f, LOCK_EX));
$m = fopen('php://memory', 'r+');
var_dump(flock($m, LOCK_EX), flock($m, LOCK_UN));
fclose($m);
fclose($f);
var_dump(file_put_contents('lock.txt', "locked write", LOCK_EX), file_get_contents('lock.txt'));

echo "--- tmpfile\n";
$t = tmpfile();
var_dump(get_resource_type($t), fwrite($t, "scratch"), fseek($t, 0), fread($t, 20), stream_get_meta_data($t)['mode']);
fclose($t);

foreach (['a.txt', 'b.txt', 'p.txt', 'lock.txt'] as $name) unlink($name);
chdir($home);
var_dump(rmdir($dir));
