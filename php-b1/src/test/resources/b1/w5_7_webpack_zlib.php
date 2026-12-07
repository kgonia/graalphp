<?php
$s = str_repeat("hello zlib, ", 64) . "\x00\xff end";
var_dump(gzuncompress(gzcompress($s)) === $s, gzinflate(gzdeflate($s, 9)) === $s, gzdecode(gzencode($s, 1)) === $s);
foreach ([ZLIB_ENCODING_RAW, ZLIB_ENCODING_DEFLATE, ZLIB_ENCODING_GZIP] as $encoding) {
    var_dump(zlib_decode(zlib_encode($s, $encoding)) === $s);
}
var_dump(bin2hex(gzcompress("abc")), bin2hex(gzdeflate("abc")), strlen(gzencode("abc")) === 23);
var_dump(gzuncompress(gzcompress($s), 10));
var_dump(@gzuncompress("garbage"), @gzinflate(""), zlib_get_coding_type());
$d = deflate_init(ZLIB_ENCODING_DEFLATE);
$out = deflate_add($d, substr($s, 0, 100), ZLIB_NO_FLUSH) . deflate_add($d, substr($s, 100), ZLIB_FINISH);
$i = inflate_init(ZLIB_ENCODING_DEFLATE);
var_dump(inflate_add($i, $out) === $s, inflate_get_status($i) === ZLIB_STREAM_END, inflate_get_read_len($i) === strlen($out));
try { gzcompress("x", 10); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
