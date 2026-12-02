<?php
// The ext/standard builtins WordPress calls: settype(), strtok(), setlocale() (the reference image's C locales),
// php_uname(), getenv(), the memory functions, ini_restore(), error_get_last()/error_clear_last(),
// parse_ini_string() and the trivial ones. Only deterministic output.

function show($label, $value) { echo $label, ': ', var_export($value, true), "\n"; }

echo "-- settype\n";
foreach (['int', 'integer', 'INT', 'float', 'double', 'string', 'bool', 'boolean', 'array', 'null'] as $type) {
    $v = '12.5abc';
    $ok = settype($v, $type);
    show($type, [$ok, $v]);
}
$f = 3.99;
settype($f, 'int');
show('float to int', $f);
$b = true;
settype($b, 'string');
show('true to string', $b);
$n = null;
settype($n, 'array');
show('null to array', $n);
$a = [1, 2];
settype($a, 'bool');
show('array to bool', $a);
$e = [];
settype($e, 'integer');
show('empty array to int', $e);
$arr = [1];
settype($arr, 'string');
show('array to string', $arr);
try { $x = 1; settype($x, 'resource'); } catch (ValueError $ex) { echo 'ValueError: ', $ex->getMessage(), "\n"; }
try { $x = 1; settype($x, 'nope'); } catch (ValueError $ex) { echo 'ValueError: ', $ex->getMessage(), "\n"; }

echo "-- strtok\n";
show('before any string', strtok('x'));
$tok = strtok("  This is\tan example\nstring ", " \n\t");
$parts = [];
while ($tok !== false) { $parts[] = $tok; $tok = strtok(" \n\t"); }
show('tokens', $parts);
show('at the end', [strtok('abc'), strtok('a')]);
show('path', [strtok('/something/else', '/'), strtok('/'), strtok('/')]);
show('empty fields', [strtok('a,,b', ','), strtok(','), strtok(','), strtok(',')]);
show('empty string', [strtok('', ','), strtok(',')]);
show('no delimiters', [strtok('abc', ''), strtok('')]);
show('null token', [strtok('first second', ' '), strtok('second', null)]);
show('binary', bin2hex(strtok("\x00a\x00b", "\x00")));
show('changing tokens', [strtok('a-b_c-d', '-'), strtok('_'), strtok('-'), strtok('-')]);
show('int arguments', [strtok(12321, 2), strtok(2)]);

echo "-- setlocale\n";
show('query all', setlocale(LC_ALL, 0));
show('query ctype', setlocale(LC_CTYPE, '0'));
show('C', setlocale(LC_ALL, 'C'));
show('after C', setlocale(LC_ALL, 0));
show('first that exists', setlocale(LC_ALL, 'de_DE', 'POSIX'));
show('array', setlocale(LC_ALL, ['xx_XX', 'C.UTF-8']));
show('missing', setlocale(LC_NUMERIC, 'nope'));
show('numeric', setlocale(LC_NUMERIC, 'C'));
show('mixed', setlocale(LC_ALL, 0));
show('bad category', [setlocale(99, 'C'), setlocale(-1, 'C')]);
show('too long', setlocale(LC_ALL, str_repeat('x', 300)));
show('reset', setlocale(LC_ALL, 'C.UTF-8'));
try { setlocale(LC_ALL); } catch (ArgumentCountError $ex) { echo 'ArgumentCountError: ', $ex->getMessage(), "\n"; }
try { setlocale(LC_ALL, new stdClass); } catch (TypeError $ex) { echo 'TypeError: ', $ex->getMessage(), "\n"; }
try { setlocale(LC_ALL, 'C', new stdClass); } catch (TypeError $ex) { echo 'TypeError: ', $ex->getMessage(), "\n"; }

echo "-- php_uname, getenv\n";
show('uname s', php_uname('s'));
show('uname m', php_uname('m'));
show('uname a', strlen(php_uname()) > 10);
foreach (['x', 'ab', ''] as $mode) {
    try { php_uname($mode); } catch (ValueError $ex) { echo 'ValueError: ', $ex->getMessage(), "\n"; }
}
show('unset variable', getenv('B1_NO_SUCH_VARIABLE_W3_3B'));
show('local only', getenv('B1_NO_SUCH_VARIABLE_W3_3B', true));
show('all', is_array(getenv()));
show('null name', is_array(getenv(null)));
try { getenv([]); } catch (TypeError $ex) { echo 'TypeError: ', $ex->getMessage(), "\n"; }

echo "-- memory\n";
$usage = memory_get_usage();
$real = memory_get_usage(true);
$peak = memory_get_peak_usage();
$realPeak = memory_get_peak_usage(true);
show('ints', is_int($usage) && is_int($real) && is_int($peak) && is_int($realPeak));
show('positive', $usage > 0 && $real > 0);
show('peak at least usage', $peak >= $usage && $realPeak >= $real);

echo "-- ini_restore\n";
show('limit', ini_get('memory_limit'));
show('set', ini_set('memory_limit', '256M'));
show('changed', ini_get('memory_limit'));
show('restore', ini_restore('memory_limit'));
show('restored', ini_get('memory_limit'));
show('unknown', ini_restore('no.such.setting'));

echo "-- error_get_last\n";
show('none yet', error_get_last());
$q = [];
echo $q['missing'] ?? '', "\n";
error_reporting(0);
echo $q['missing'], "\n";
error_reporting(E_ALL);
show('hidden one', error_get_last());
show('clear', error_clear_last());
show('cleared', error_get_last());
echo intdiv(1, 1), str_repeat('-', 0), "\n";
$s = 'abc';
echo $s[10] ?? 'unset', "\n";
echo $q['shown'], "\n";
show('shown one', error_get_last());
try { error_get_last(1); } catch (ArgumentCountError $ex) { echo 'ArgumentCountError: ', $ex->getMessage(), "\n"; }

echo "-- parse_ini_string\n";
define('W3_INI_CONSTANT', 'from a constant');
$ini = <<<'INI'
; a comment
[first]
name = "quoted value"
plain = bare words here
number = 42
float = 3.14
octal = 0755
enabled = on
disabled = off
nothing = null
empty =
flags = E_ALL & E_WARNING
mine = W3_INI_CONSTANT
version = PHP_EOL
list[] = one
list[] = two
map[key] = value
map[7] = seven
env = ${B1_NO_SUCH_VARIABLE_W3_3B:-fallback}
concat = "a"b"c"
[second]
5 = five
-3 = minus three
INI;
show('normal', parse_ini_string($ini));
show('sections', parse_ini_string($ini, true));
show('raw', parse_ini_string($ini, true, INI_SCANNER_RAW));
show('typed', parse_ini_string($ini, true, INI_SCANNER_TYPED));
show('nul ends it', parse_ini_string("a = 1\0b = 2"));
show('repeated section', parse_ini_string("[s]\na=1\n[s]\nb=2", true));
show('syntax error', parse_ini_string("x=1\n= bad"));
show('bad mode', parse_ini_string('x=1', false, 7));
show('unterminated', parse_ini_string('x = "open'));
show('empty', parse_ini_string(''));

echo "-- the trivial ones\n";
show('is_float', [is_float(1.0), is_float(1), is_double(2.5), is_double('2.5')]);
show('flush', flush());
show('set_time_limit', set_time_limit(5));
