<?php
// ext/zlib (W5-7): one-shot and incremental compression byte-identical to PHP 8.5.13 (zlib 1.3.1), decoding,
// max_length, warnings, ValueErrors and TypeErrors.
function t($f) {
    try {
        var_dump($f());
    } catch (Throwable $e) {
        echo get_class($e), ': ', $e->getMessage(), "\n";
    }
}
function chain($n) {
    $s = '';
    $h = 'k';
    while (strlen($s) < $n) {
        $h = md5($h);
        $s .= $h . ' ' . strlen($s) % 89 . "\n";
    }
    return substr($s, 0, $n);
}

// every level and encoding over empty, short, text, repetitive and incompressible inputs
$inputs = ['empty' => '', 'short' => 'x', 'hello' => 'hello hello hello world',
    'text' => str_repeat("The quick brown fox jumps over the lazy dog. ", 70), 'rep' => str_repeat('abcd', 26000),
    'chain' => chain(100000), 'bin' => implode('', array_map(fn($i) => md5((string) $i, true), range(1, 6000)))];
foreach ($inputs as $name => $data) {
    foreach (range(-1, 9) as $level) {
        $raw = gzdeflate($data, $level);
        $gz = gzencode($data, $level);
        $zl = gzcompress($data, $level);
        $ok = gzinflate($raw) === $data && gzdecode($gz) === $data && gzuncompress($zl) === $data
            && zlib_decode($raw) === $data && zlib_decode($gz) === $data && zlib_decode($zl) === $data
            && zlib_encode($data, ZLIB_ENCODING_GZIP, $level) === $gz
            && gzdeflate($data, $level, ZLIB_ENCODING_DEFLATE) === $zl;
        echo $name, ' ', $level, ' ', strlen($raw), ' ', md5($raw), ' ', strlen($gz), ' ', md5($gz), ' ', strlen($zl),
            ' ', md5($zl), ' ', $ok ? 'ok' : 'BAD', "\n";
    }
}
echo bin2hex(gzencode('x')), ' ', bin2hex(gzcompress('')), ' ', bin2hex(gzdeflate('abcabcabc', 0)), "\n";

// argument checks
t(fn() => gzcompress('x', 10));
t(fn() => gzcompress('x', -2));
t(fn() => gzdeflate('x', 1, 99));
t(fn() => zlib_encode('x', 99));
t(fn() => zlib_encode('x', ZLIB_ENCODING_RAW, 12));
t(fn() => zlib_encode('x', 47));
t(fn() => gzinflate('x', -1));
t(fn() => gzcompress());
t(fn() => gzcompress([]));
t(fn() => gzcompress('x', 'y'));
t(fn() => zlib_get_coding_type());

// decoding: errors, max_length, truncation, trailing data
$c = gzcompress('hello');
t(fn() => gzinflate('not deflate data'));
t(fn() => gzuncompress('x'));
t(fn() => gzdecode('x'));
t(fn() => zlib_decode('x'));
t(fn() => gzinflate(''));
t(fn() => gzuncompress($c, 2));
t(fn() => gzuncompress($c, 5));
t(fn() => gzuncompress($c . 'trailing'));
t(fn() => gzdecode(substr(gzencode('hello'), 0, -1)));
t(fn() => gzdecode(substr(gzencode('hello'), 0, -2)));
t(fn() => zlib_decode(gzdeflate('raw data here')));
// php_zlib_inflate_rounds stops on max_length only between rounds: 99999 still returns all 100000 bytes
t(fn() => strlen(gzinflate(gzdeflate(str_repeat('ab', 50000)), 99999)));
t(fn() => gzinflate(gzdeflate(str_repeat('ab', 50000)), 1000));
t(fn() => strlen(gzinflate(gzdeflate(str_repeat('ab', 50000)), 100000)));
t(fn() => strlen(gzinflate(gzdeflate(str_repeat("\0", 3000000)))));
t(fn() => gzuncompress("\x78\xbb\x00\x00\x00\x01\x03\x00"));

// gzip headers: FNAME, FCOMMENT, FEXTRA, FHCRC (good and bad), reserved flags, bad method
$body = gzdeflate('payload!');
$trail = pack('V', crc32('payload!')) . pack('V', 8);
function hdr($flags, $extra = '') {
    return "\x1f\x8b\x08" . chr($flags) . "\0\0\0\0\0\x03" . $extra;
}
$h3 = hdr(2);
$h7 = hdr(1 | 2 | 4 | 8 | 16, "\x02\x00xyname\0com\0");
$headers = [hdr(8 | 16, "name.txt\0comment\0"), hdr(4, "\x03\x00abc"), $h3 . pack('v', crc32($h3) & 0xffff),
    hdr(2) . "\x00\x00", hdr(0x20), "\x1f\x8b\x07\x00\0\0\0\0\0\x03", $h7 . pack('v', crc32($h7) & 0xffff)];
foreach ($headers as $k => $h) {
    echo "header $k\n";
    t(fn() => gzdecode($h . $body . $trail));
    t(fn() => zlib_decode($h . $body . $trail));
    $i = inflate_init(ZLIB_ENCODING_GZIP);
    $r = '';
    foreach (str_split($h . $body . $trail) as $byte) {
        $x = inflate_add($i, $byte);
        if ($x === false) {
            $r = false;
            break;
        }
        $r .= $x;
    }
    var_dump($r, inflate_get_status($i), inflate_get_read_len($i));
}
t(fn() => gzdecode(hdr(0) . $body . pack('V', 1) . pack('V', 8)));
t(fn() => gzdecode(hdr(0) . $body . pack('V', crc32('payload!')) . pack('V', 9)));

// deflate_init/deflate_add over options, flush modes and chunking; inflate_* back
$data = [str_repeat('hello world ', 3000), chain(70000)];
$encodings = ['raw' => ZLIB_ENCODING_RAW, 'gzip' => ZLIB_ENCODING_GZIP, 'deflate' => ZLIB_ENCODING_DEFLATE];
$flushes = [ZLIB_NO_FLUSH, ZLIB_PARTIAL_FLUSH, ZLIB_SYNC_FLUSH, ZLIB_FULL_FLUSH, ZLIB_BLOCK];
$optionSets = [[], ['level' => 1], ['level' => 9, 'memory' => 9], ['memory' => 1], ['window' => 9], ['window' => 8],
    ['strategy' => ZLIB_FILTERED], ['strategy' => ZLIB_HUFFMAN_ONLY], ['strategy' => ZLIB_RLE],
    ['strategy' => ZLIB_FIXED], ['level' => 0], ['dictionary' => 'hello world'], ['dictionary' => ['hello', 'world']],
    ['level' => 3, 'window' => 10, 'memory' => 3]];
foreach ($encodings as $en => $e) {
    foreach ($optionSets as $oi => $o) {
        $ctx = deflate_init($e, $o);
        if ($ctx === false) {
            echo "$en $oi false\n";
            continue;
        }
        foreach ($data as $di => $d) {
            foreach ($flushes as $f) {
                $out = '';
                foreach (str_split($d, 7001) as $chunk) {
                    $out .= deflate_add($ctx, $chunk, $f);
                }
                $out .= deflate_add($ctx, '', ZLIB_FINISH);
                $ictx = inflate_init($e, isset($o['dictionary']) ? ['dictionary' => $o['dictionary']] : []);
                $back = '';
                foreach (str_split($out, 1000) as $c) {
                    $r = inflate_add($ictx, $c, ZLIB_SYNC_FLUSH);
                    if ($r === false) {
                        $back = false;
                        break;
                    }
                    $back .= $r;
                }
                echo "$en $oi $di $f ", strlen($out), ' ', md5($out), ' ', $back === $d ? 'ok' : 'BAD', ' ',
                    inflate_get_status($ictx), ' ', inflate_get_read_len($ictx), "\n";
            }
        }
    }
}
$ctx = deflate_init(ZLIB_ENCODING_RAW, ['level' => 0]);
echo bin2hex(deflate_add($ctx, 'abc', ZLIB_NO_FLUSH)), '|', bin2hex(deflate_add($ctx, 'def', ZLIB_FINISH)), '|',
    bin2hex(deflate_add($ctx, 'ghi', ZLIB_FINISH)), "\n";
$ctx = deflate_init(ZLIB_ENCODING_DEFLATE);
echo bin2hex(deflate_add($ctx, '', ZLIB_FINISH)), ' ', var_export(deflate_add($ctx, '', ZLIB_SYNC_FLUSH), true), "\n";
$o = new stdClass;
$o->level = 1;
$o->dictionary = 'abc';
t(fn() => bin2hex(deflate_add(deflate_init(ZLIB_ENCODING_DEFLATE, $o), 'abcabcabc', ZLIB_FINISH)));
t(fn() => bin2hex(deflate_add(deflate_init(ZLIB_ENCODING_GZIP, ['dictionary' => 'abc']), 'abcabcabc', ZLIB_FINISH)));
t(fn() => bin2hex(deflate_add(deflate_init(ZLIB_ENCODING_DEFLATE, ['window' => 8]), 'abcabcabc', ZLIB_FINISH)));

// option and context errors
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['level' => 10]));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['memory' => 0]));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['window' => 16]));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['strategy' => 5]));
t(fn() => deflate_init(99));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, 'x'));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['dictionary' => 5]));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['dictionary' => ['a', '']]));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['dictionary' => ["a\0b"]]));
t(fn() => deflate_init(ZLIB_ENCODING_RAW, ['window' => 8]));
t(fn() => inflate_init(ZLIB_ENCODING_RAW, ['window' => 16]));
t(fn() => inflate_init(42));
t(fn() => deflate_add(deflate_init(ZLIB_ENCODING_RAW), 'x', 99));
t(fn() => inflate_add(inflate_init(ZLIB_ENCODING_RAW), 'x', 99));
t(fn() => deflate_add('nope', 'x'));
t(fn() => inflate_add(deflate_init(ZLIB_ENCODING_RAW), 'x'));
t(fn() => inflate_get_status(new stdClass));
t(fn() => new DeflateContext());
t(fn() => new InflateContext());
t(fn() => clone deflate_init(ZLIB_ENCODING_RAW));
var_dump(deflate_init(ZLIB_ENCODING_GZIP), inflate_init(ZLIB_ENCODING_GZIP));

// inflate statuses: preset dictionaries, data errors, partial input, FINISH, trailing data, reset after the end
$dc = deflate_add(deflate_init(ZLIB_ENCODING_DEFLATE, ['dictionary' => 'hello']), 'hello hello', ZLIB_FINISH);
$c = gzcompress('hello');
$i = inflate_init(ZLIB_ENCODING_DEFLATE);
t(fn() => inflate_add($i, $dc));
var_dump(inflate_get_status($i), inflate_get_read_len($i));
$i = inflate_init(ZLIB_ENCODING_DEFLATE, ['dictionary' => 'wrong']);
t(fn() => inflate_add($i, $dc));
var_dump(inflate_get_status($i));
$i = inflate_init(ZLIB_ENCODING_DEFLATE, ['dictionary' => 'hello']);
t(fn() => inflate_add($i, $dc));
var_dump(inflate_get_status($i), inflate_get_read_len($i));
t(fn() => inflate_add($i, $c));
var_dump(inflate_get_status($i), inflate_get_read_len($i));
$i = inflate_init(ZLIB_ENCODING_RAW);
t(fn() => inflate_add($i, "\xff\xff\xff"));
var_dump(inflate_get_status($i), inflate_get_read_len($i));
$i = inflate_init(ZLIB_ENCODING_DEFLATE);
t(fn() => inflate_add($i, substr($c, 0, 4)));
var_dump(inflate_get_status($i), inflate_get_read_len($i));
t(fn() => inflate_add($i, '', ZLIB_FINISH));
var_dump(inflate_get_status($i));
t(fn() => inflate_add($i, substr($c, 4) . 'extra', ZLIB_FINISH));
var_dump(inflate_get_status($i), inflate_get_read_len($i));
$big = gzdeflate(str_repeat('z', 100000));
$i = inflate_init(ZLIB_ENCODING_RAW);
t(fn() => strlen(inflate_add($i, $big, ZLIB_FINISH)));
var_dump(inflate_get_status($i));
$i = inflate_init(ZLIB_ENCODING_RAW);
t(fn() => strlen(inflate_add($i, substr($big, 0, 50), ZLIB_FINISH)));
var_dump(inflate_get_status($i));

// the gz* aliases of the file functions
$f = fopen('php://memory', 'w+');
var_dump(gzwrite($f, "line1\nline2\n"), gzputs($f, "line3\n", 3), gzrewind($f), gzgets($f), gzgetc($f), gztell($f),
    gzseek($f, 0), gzread($f, 4), gzeof($f));
var_dump(gzclose($f));
foreach (['ob_gzhandler', 'zlib_get_coding_type', 'gzfile', 'gzopen', 'readgzfile', 'gzpassthru', 'zlib_encode',
    'deflate_init', 'inflate_get_read_len'] as $fn) {
    echo $fn, ' ', function_exists($fn) ? 'yes' : 'no', "\n";
}
var_dump(class_exists('DeflateContext'), class_exists('InflateContext'), zlib_get_coding_type(), ZLIB_VERSION,
    ZLIB_VERNUM, defined('ZLIB_ENCODING_ANY'), FORCE_GZIP, ZLIB_BLOCK);
