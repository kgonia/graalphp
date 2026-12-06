<?php
// fseek() with SEEK_CUR to before the start: _php_stream_seek hands php://memory a negative SEEK_SET, which resets
// the memory's offset to 0 and leaves the stream with no position (ftell() false) while fseek() fails; a following
// read or write starts at the beginning. php://temp's inner stream and a plain file refuse it and change nothing,
// as does a negative SEEK_SET given as such on every stream.

function probe($label, $uri) {
    echo "-- $label\n";
    $m = fopen($uri, 'w+');
    fwrite($m, 'abcdef');
    var_dump(fseek($m, -100, SEEK_CUR), ftell($m), fread($m, 3), ftell($m));
    $m = fopen($uri, 'w+');
    fwrite($m, 'abcdef');
    var_dump(fseek($m, -7, SEEK_CUR), fwrite($m, 'XY'), ftell($m));
    rewind($m);
    var_dump(stream_get_contents($m));
    $m = fopen($uri, 'w+');
    fwrite($m, 'abcdef');
    var_dump(fseek($m, -7, SEEK_CUR), stream_get_contents($m), ftell($m), feof($m));
    $m = fopen($uri, 'w+');
    fwrite($m, 'abcdef');
    var_dump(fseek($m, -7, SEEK_CUR), fseek($m, 2, SEEK_CUR), ftell($m), fread($m, 10));
    $m = fopen($uri, 'w+');
    fwrite($m, 'abcdef');
    var_dump(fseek($m, -1, SEEK_SET), ftell($m), fread($m, 2));
    $m = fopen($uri, 'w+');
    fwrite($m, 'abcdef');
    fseek($m, 3);
    var_dump(fseek($m, -3, SEEK_CUR), ftell($m), fseek($m, -4, SEEK_CUR), ftell($m), fgets($m));
}

probe('php://memory', 'php://memory');
probe('php://temp', 'php://temp');
probe('php://temp/maxmemory:2', 'php://temp/maxmemory:2');
$file = tempnam(sys_get_temp_dir(), 'seek');
probe('plain file', $file);
unlink($file);
