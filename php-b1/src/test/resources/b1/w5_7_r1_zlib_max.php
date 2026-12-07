<?php
// W5-7 R1: gzinflate()/gzuncompress()/gzdecode()/zlib_decode() max_length on either side of each size (P1-1: B1 was
// already exact; a clamp at max_length would make max 109 of a 110-byte payload fail where PHP returns it)
$payloads = [str_repeat("abcdefghij", 11), str_repeat("xyz", 5000), implode(",", range(1, 400)), hash('sha512', 'x', true) . str_repeat("ab", 70)];
foreach ($payloads as $i => $s) {
    $n = strlen($s);
    foreach (['gzdeflate' => 'gzinflate', 'gzcompress' => 'gzuncompress', 'gzencode' => 'gzdecode', 'zlib_encode' => 'zlib_decode'] as $enc => $dec) {
        $c = $enc === 'zlib_encode' ? zlib_encode($s, ZLIB_ENCODING_DEFLATE) : $enc($s);
        $line = "";
        $lo = max(1, $n - 40);
        for ($m = 1; $m <= $n + 3; $m++) {
            if ($m > 30 && $m < $lo && $m % 97 != 0) continue;
            $r = @$dec($c, $m);
            $line .= $r === false ? "F" : (strlen($r) === $n ? "." : "?");
        }
        echo "$i $dec $n: $line\n";
    }
}
echo error_get_last()['message'], "\n";
