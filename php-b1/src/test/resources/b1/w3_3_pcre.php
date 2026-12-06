<?php
// W3-3: ext/pcre through the shared core (PcreCore), the same on Truffle PHP and B1.
function show($label, $value) {
    echo $label, ': ', var_export($value, true), "\n";
}

show('match', preg_match('/(\d+)-(\d+)/', 'tel 12-34 x', $m));
show('m', $m);
show('offset', preg_match('/(\d+)-(\d+)/', 'tel 12-34 x', $m, PREG_OFFSET_CAPTURE));
show('m', $m);
show('named', preg_match('/(?<year>\d{4})-(?<month>\d\d)/', 'on 2026-11 ok', $m));
show('m', $m);
show('unmatched', preg_match('/(a)(b)?(c)/', 'ac', $m));
show('m', $m);
show('unmatched-null', preg_match('/(a)(b)?(c)/', 'ac', $m, PREG_UNMATCHED_AS_NULL));
show('m', $m);
show('nomatch', preg_match('/z/', 'abc', $m));
show('m', $m);
show('neg-offset', preg_match('/b/', 'abcb', $m, PREG_OFFSET_CAPTURE, -1));
show('m', $m);
show('all', preg_match_all('/(\w)(\d)/', 'a1 b2 c3', $m));
show('m', $m);
show('all-set', preg_match_all('/(\w)(\d)/', 'a1 b2 c3', $m, PREG_SET_ORDER));
show('m', $m);
show('all-named', preg_match_all('/(?<l>\w)(?<d>\d)/', 'a1 b2', $m));
show('m', $m);
show('all-empty', preg_match_all('/x*/', 'axb', $m));
show('m', $m);
show('utf8', preg_match_all('/./u', 'zażółć', $m));
show('m', $m);
show('mark', preg_match('/(*MARK:first)a|(*MARK:second)b/', 'b', $m));
show('m', $m);

show('replace', preg_replace('/(\w+) (\w+)/', '$2 ${1}!\\0', 'hello world'));
show('replace-arr', preg_replace(['/a/', '/b/'], ['b', 'c'], 'aabb'));
show('replace-short', preg_replace(['/a/', '/b/'], ['x'], 'ab'));
show('replace-subjects', preg_replace('/\d/', '#', ['k' => 'a1', 5 => 'b22', 'none']));
show('replace-limit', preg_replace('/o/', '0', 'foo boo', 2, $count));
show('count', $count);
show('replace-empty', preg_replace('/x*/', '-', 'abc'));
show('replace-escape', preg_replace('/b/', '\\\\$0 \$0', 'abc'));
show('filter', preg_filter('/\d/', '#', ['a1', 'bb', 'c3']));
show('filter-str', preg_filter('/\d/', '#', 'none'));
show('callback', preg_replace_callback('/\d+/', function ($g) { return $g[0] * 2; }, 'a1 b20 c300', -1, $count));
show('count', $count);
show('callback-named', preg_replace_callback('/(?<w>\w)(\d)/', fn($g) => strtoupper($g['w']) . $g[2], 'a1-b2'));
show('callback-array', preg_replace_callback_array([
    '/\d+/' => fn($g) => '<' . $g[0] . '>',
    '/[aeiou]/' => fn($g) => strtoupper($g[0]),
], 'abc 12 def 3', -1, $count));
show('count', $count);
show('callback-array-subjects', preg_replace_callback_array(['/b/' => fn($g) => 'B'], ['x' => 'abc', 'y' => 'bbb']));
try {
    preg_replace_callback_array([1 => fn($g) => ''], 'a');
} catch (TypeError $e) {
    show('TypeError', $e->getMessage());
}
try {
    preg_replace_callback_array(['/a/' => 'no_such_function'], 'a');
} catch (TypeError $e) {
    show('TypeError', $e->getMessage());
}
try {
    preg_replace('/a/', ['x'], 'a');
} catch (TypeError $e) {
    show('TypeError', $e->getMessage());
}

show('split', preg_split('/[\s,]+/', "a, b  c,d"));
show('split-limit', preg_split('/,/', 'a,b,c,d', 2));
show('split-noempty', preg_split('//', 'abc', -1, PREG_SPLIT_NO_EMPTY));
show('split-delim', preg_split('/(-)/', 'a-b-c', -1, PREG_SPLIT_DELIM_CAPTURE));
show('split-offset', preg_split('/ /', 'ab cd', -1, PREG_SPLIT_OFFSET_CAPTURE));
show('quote', preg_quote('Hello.World?(1+1=2) #/', '/'));
show('quote-nul', bin2hex(preg_quote("a\0b")));
show('grep', preg_grep('/^\d+$/', ['1', 'a', 'x' => '22', '3b']));
show('grep-invert', preg_grep('/^\d+$/', ['1', 'a', 'x' => '22', '3b'], PREG_GREP_INVERT));

$level = error_reporting(0);
show('bad', preg_match('/(/', 'x'));
error_reporting($level);
show('last', preg_last_error());
show('last-msg', preg_last_error_msg());
show('backtrack', preg_match('/(?:\D+|<\d+>)*[!?]/', 'foobar foobar foobar'));
show('last', preg_last_error());
show('last-msg', preg_last_error_msg());
show('bad-utf8', preg_match('/./u', "\xff"));
show('last', preg_last_error());
show('last-msg', preg_last_error_msg());
show('ok', preg_match('/a/', 'a'));
show('last', preg_last_error());
show('constants', [PREG_PATTERN_ORDER, PREG_SET_ORDER, PREG_OFFSET_CAPTURE, PREG_UNMATCHED_AS_NULL,
    PREG_SPLIT_NO_EMPTY, PREG_SPLIT_DELIM_CAPTURE, PREG_SPLIT_OFFSET_CAPTURE, PREG_GREP_INVERT,
    PREG_NO_ERROR, PREG_INTERNAL_ERROR, PREG_BACKTRACK_LIMIT_ERROR, PREG_RECURSION_LIMIT_ERROR,
    PREG_BAD_UTF8_ERROR, PREG_BAD_UTF8_OFFSET_ERROR, PREG_JIT_STACKLIMIT_ERROR]);
echo preg_replace('/(?<=\d)(?=(\d{3})+$)/', ',', '1234567'), "\n";
echo implode('|', preg_split('/\R/', "a\r\nb\nc")), "\n";
