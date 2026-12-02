<?php
// Stream offsets past what a memory stream holds (W3-3b Slice 3): php-src's ms->fpos is a size_t, so a seek past
// the end by nearly PHP_INT_MAX tells a negative offset, PHP_INT_MIN from the end fails, SEEK_CUR saturates at
// PHP_INT_MAX, and reads there find nothing; ftruncate() extends an "a" stream with zeros.
foreach (['php://memory', 'php://temp'] as $uri) {
    echo "== $uri\n";
    $m = fopen($uri, 'w+');
    fwrite($m, 'abc');
    var_dump(fseek($m, PHP_INT_MAX - 8), ftell($m), fread($m, 4), feof($m));
    var_dump(fseek($m, PHP_INT_MIN, SEEK_END), ftell($m));
    var_dump(fseek($m, PHP_INT_MAX, SEEK_END), ftell($m), fread($m, 4));
    var_dump(fseek($m, 5, SEEK_END), ftell($m), fwrite($m, 'q'), ftell($m), fstat($m)['size']);
    rewind($m);
    var_dump(bin2hex(stream_get_contents($m)));
    var_dump(fseek($m, 3000000000), ftell($m), fread($m, 10), feof($m), ftell($m));
    var_dump(fseek($m, PHP_INT_MAX), fseek($m, 10, SEEK_CUR), ftell($m));
    var_dump(fseek($m, 100), fseek($m, PHP_INT_MAX, SEEK_CUR), ftell($m));
    var_dump(fseek($m, -1), ftell($m), fseek($m, -10, SEEK_END), ftell($m));
    var_dump(fseek($m, 2147483647), fwrite($m, ''));
    var_dump(fseek($m, 1), ftruncate($m, 0), ftell($m), fwrite($m, 'z'), ftell($m));
    rewind($m);
    var_dump(bin2hex(stream_get_contents($m)));
}
$f = tempnam(sys_get_temp_dir(), 'x');
file_put_contents($f, 'abc');
$h = fopen($f, 'a');
var_dump(ftruncate($h, 10));
clearstatcache();
var_dump(filesize($f), ftell($h));
fwrite($h, 'Z');
clearstatcache();
var_dump(filesize($f), bin2hex(file_get_contents($f)));
fclose($h);
$h = fopen($f, 'a+');
var_dump(ftruncate($h, 20));
clearstatcache();
var_dump(filesize($f));
fclose($h);
unlink($f);
