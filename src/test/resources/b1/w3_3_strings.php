<?php
// W3-3: string, html, url, encoding, mbstring and sprintf builtins through the shared core, on Truffle PHP and B1.
function show($label, $value) {
    echo $label, ': ', var_export($value, true), "\n";
}

// sprintf family (SprintfCore)
echo sprintf('%05.2f|%-6s|%+d|%x|%X|%o|%b|%c|%e|%E|%g|%G|%%|%u', 3.14159, 'ab', 5, 255, 255, 8, 5, 65, 1234.5, 0.00012, 0.00001234, 1e20, -1), "\n";
echo sprintf("%'*10s|%-'#10s|%10.4f|%-10d|%s", 'pad', 'left', M_PI, -42, true), "\n";
echo sprintf('%2$s %1$s %2$s', 'world', 'hello'), "\n";
echo vsprintf('%04d-%02d-%02d', [2026, 11, 28]), "\n";
echo sprintf('%.3e|%10.2e|%h|%H|%.1f|%.0f|%5.1f', 0.000123456, 123456.789, 1e100, 1e-10, 0.05, 2.5, -0.04), "\n";
echo sprintf('[%s] [%5s] [%-5s] [%.2s]', null, 'abc', 'abc', 'abcdef'), "\n";
printf("printf %s %d\n", 'ok', '12abc');
$n = printf('');
show('printf-len', $n);
show('vprintf', vprintf("%s-%s\n", ['a', 'b']));
try {
    sprintf('%d %d', 1);
} catch (ArgumentCountError $e) {
    show('ArgumentCountError', $e->getMessage());
}
try {
    vsprintf('%d %d', [1]);
} catch (ValueError $e) {
    show('ValueError', $e->getMessage());
}
try {
    sprintf('%z', 1);
} catch (ValueError $e) {
    show('ValueError', $e->getMessage());
}

// html (HtmlCore)
show('hsc', htmlspecialchars("<a href='x'>T&amp;C \"q\"</a>"));
show('hsc-noquotes', htmlspecialchars("<'\">", ENT_NOQUOTES));
show('hsc-nodouble', htmlspecialchars('&amp; &lt; &bogus; &#38; &', ENT_QUOTES, 'UTF-8', false));
show('hsc-invalid', htmlspecialchars("a\xffb"));
show('hsc-invalid-strict', htmlspecialchars("a\xffb", ENT_QUOTES));
show('hsc-html5', htmlspecialchars("'", ENT_QUOTES | ENT_HTML5));
show('hsc-clean', htmlspecialchars('plain text'));
show('entities', htmlentities('café ñ © € <b>'));
show('entities-latin1', bin2hex(htmlentities("caf\xe9", ENT_QUOTES, 'ISO-8859-1')));
show('decode', htmlspecialchars_decode('&lt;p&gt; &amp;amp; &quot;q&quot; &#039;s&#039; &eacute;'));
show('entity-decode', html_entity_decode('&eacute;&nbsp;&copy;&#8364;&#x41;&hellip;&apos;&bogus;'));
show('entity-decode-html5', html_entity_decode('&apos;&NotEqualTilde;&nbsp;', ENT_QUOTES | ENT_HTML5));
show('table', get_html_translation_table(HTML_SPECIALCHARS));
show('table-count', count(get_html_translation_table(HTML_ENTITIES)));

// mbstring (MbCore)
show('mb_strlen', mb_strlen('zażółć gęślą'));
show('mb_substr', mb_substr('zażółć gęślą', 2, 4));
show('mb_substr-neg', mb_substr('zażółć gęślą', -5));
show('mb_substr-neglen', mb_substr('zażółć gęślą', 1, -3));
show('mb_strtoupper', mb_strtoupper('zażółć straße'));
show('mb_strtolower', mb_strtolower('ZAŻÓŁĆ ÇA'));
show('mb_check', [mb_check_encoding('zażółć'), mb_check_encoding("a\xffb"), mb_check_encoding('abc', 'ASCII'),
    mb_check_encoding('ż', 'ASCII'), mb_check_encoding(['k' => 'ż', 'ok'])]);
show('mb_scrub', mb_scrub("a\xffb\xe2\x82"));
show('mb_ord', [mb_ord('€'), mb_ord('A'), mb_ord("\xff")]);
show('mb_chr', [mb_chr(0x20AC), mb_chr(65), mb_chr(0xD800)]);
show('mb_internal', mb_internal_encoding());
show('mb_subst', mb_substitute_character());
mb_substitute_character(0x3F);
mb_substitute_character('none');
show('mb_scrub-none', mb_scrub("a\xffb"));
mb_substitute_character(0x2A);
show('mb_scrub-star', mb_scrub("a\xffb"));
show('mb_ascii', mb_substr('abcdef', 1, 3, 'ASCII'));

// strings (StringCore)
show('case', [strtolower('ÀBC Déf'), strtoupper('àbc déf'), ucfirst('élan'), lcfirst('ABC'), ucwords('hello big-world', ' -')]);
show('trim', [trim("  \t\nx \0"), rtrim('xxayxx', 'x'), ltrim('0012', '0'), trim('[abc]', '[]'), trim('abcba', 'a..b')]);
show('replace', [str_replace(['a', 'b'], ['b', 'c'], 'ab', $c), $c, str_ireplace('HELLO', 'bye', 'hello Hello'), strtr('Hi all', ['Hi' => 'Hello', 'all' => 'world']), strtr('abc', 'ab', 'xy')]);
show('pos', [strpos('hello', 'l'), strrpos('hello', 'l'), stripos('HeLLo', 'll'), strripos('HeLLo', 'L'), strpos('abc', 'd'), str_contains('abc', ''), str_starts_with('abc', 'ab'), str_ends_with('abc', 'bc')]);
show('sub', [substr('hello', -3, 2), substr_count('hello hello', 'll'), substr_replace('Hello', 'J', 0, 1), substr_compare('Hello', 'ello', 1), strstr('user@host', '@', true), strrchr('a/b/c', '/'), stristr('HayStack', 'st')]);
show('explode', [explode(',', 'a,b,,c'), explode(',', 'a,b,c', -1), explode(',', 'a,b,c', 2), implode('-', [1, 2.5, true, null, 'x'])]);
show('split', [str_split('abcdef', 4), str_pad('5', 3, '0', STR_PAD_LEFT), str_pad('ab', 7, '-=', STR_PAD_BOTH), str_repeat('ab', 3), strrev('abc'), wordwrap('The quick brown fox', 10, "\n", true), chunk_split('abcd', 2, '|')]);
show('cmp', [strcmp('a', 'b'), strcasecmp('HELLO', 'hello'), strncmp('abcd', 'abcf', 3), strncasecmp('ABx', 'aby', 2), strnatcmp('img12', 'img10'), strnatcasecmp('A1', 'a2')]);
show('slashes', [addslashes("O'Re\"il\\ly"), stripslashes('O\\\'Re'), addcslashes("foo[bar]\n", 'A..Z'), stripcslashes('a\\tb\\x41'), quotemeta('1+1=2?')]);
show('url', [urlencode('a b&c=d/é'), rawurlencode('a b+'), urldecode('a%20b+c'), rawurldecode('a+b%2B')]);
show('enc', [base64_encode('hello'), base64_decode('aGVsbG8='), bin2hex('abc'), hex2bin('616263'), md5('a'), sha1('a'), crc32('hello'), hash('sha256', 'abc'), hash_hmac('md5', 'data', 'key')]);
show('number', [number_format(1234567.891), number_format(1234567.891, 2), number_format(1234.5, 2, ',', '.'), number_format(-0.4), number_format(0.5)]);
show('misc', [nl2br("a\nb\r\nc"), strspn('42 apples', '0123456789'), strcspn('abcd', 'cd'), strpbrk('This is', 'st'), similar_text('World', 'Word'), levenshtein('kitten', 'sitting'), ucwords('o\'neil mc-d')]);
show('path', [dirname('/a/b/c.txt'), dirname('/a/b/c', 2), basename('/a/b/c.txt', '.txt'), pathinfo('/a/b/c.tar.gz')]);
show('ctype', [ctype_digit('123'), ctype_alpha('abC'), ctype_space(" \n"), ctype_xdigit('fF0'), ctype_punct('!?'), ctype_alnum('a1-')]);
show('version', [version_compare('5.2', '5.10'), version_compare('1.0rc1', '1.0', '<'), version_compare('8.5.0', '8.5', '>=')]);

// arrays (SortCore and the array module)
$a = [3 => 'c', 1 => 'a', 2 => 'b', 'x' => 'a'];
asort($a);
show('asort', $a);
$b = ['banana' => 3, 'apple' => 1, 'cherry' => 2];
ksort($b);
show('ksort', $b);
arsort($b);
show('arsort', $b);
$n = ['10', 9, '9a', 1.5, true, null, 'abc'];
sort($n);
show('sort-mixed', $n);
$s = ['img12.png', 'img10.png', 'IMG2.png', 'img1.png'];
natcasesort($s);
show('natcasesort', $s);
$u = [5, 3, 8, 1];
usort($u, fn($x, $y) => $y - $x);
show('usort', $u);
$k = ['b' => 1, 'a' => 2, 'c' => 0];
uksort($k, 'strcmp');
show('uksort', $k);
sort($s, SORT_STRING | SORT_FLAG_CASE);
show('sort-flag-case', $s);
rsort($u, SORT_STRING);
show('rsort-string', $u);
show('array-fns', [array_unique([1, '1', 2, 2.0, 'a', 'A']), array_count_values(['a', 'b', 'a', 1, '1']), array_flip(['a', 'b']),
    array_slice([1, 2, 3, 4], 1, 2), array_slice(['a' => 1, 5 => 2, 3], 1, 2, true), array_search('1', [0, 1, '1']), in_array('abc', [0]),
    array_sum([1, 2.5, '3']), array_product([2, '3']), array_pad([1], -3, 0), array_chunk([1, 2, 3], 2, true), array_fill(5, 2, 'x'),
    array_combine(['a', 'b'], [1, 2]), array_diff([1, 2, 3], ['2']), array_intersect_key(['a' => 1, 'b' => 2], ['a' => 0]),
    array_column([['id' => 1, 'n' => 'a'], ['id' => 2, 'n' => 'b']], 'n', 'id'), range(1, 9, 4), range(10, 0, -5)]);
show('array-merge', [array_merge([1, 2], ['a' => 1], [3]), array_replace([1, 2], [1 => 'b'])]);

// math
show('math', [round(2.5), round(-2.5), round(1.955, 2), round(1234.5678, -2), floor(-1.5), ceil(-1.5), intdiv(7, 2), fmod(7.5, 2), abs(-5), max([1, '5', 3]), min(2, '10'), pow(2, -1), pow(2, 63), base_convert('ff', 16, 2), bindec('1111'), hexdec('ff'), octdec('777'), dechex(255), log(M_E), sqrt(2)]);

// output buffering (B1's own; Truffle's own)
ob_start();
echo 'inner';
ob_start(fn($s) => strtoupper($s));
echo 'nested';
ob_end_flush();
$captured = ob_get_clean();
show('ob', [$captured, ob_get_level()]);
ob_start();
echo 'x';
show('ob-len', [ob_get_length(), ob_get_level()]);
ob_end_clean();
show('ob-false', ob_get_contents());
