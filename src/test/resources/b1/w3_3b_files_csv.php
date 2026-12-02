<?php
// W3-3b files: fputcsv, fgetcsv and str_getcsv: quoting, enclosures over several lines, escapes, the eol
// parameter, empty and blank lines, the $escape deprecation and the argument errors.
$m = fopen('php://memory', 'w+');

echo "--- fputcsv\n";
var_dump(fputcsv($m, ['a', 'b c', 'd,e', "f\"g", "h\ni", '', null, 1, 2.5, true, false], ',', '"', '\\'));
var_dump(fputcsv($m, ['x', 'y\\"z', ' lead', "tab\tx", "cr\rx"], ';', "'", '\\', "\r\n"));
var_dump(fputcsv($m, [], ',', '"', ''));
var_dump(fputcsv($m, ['no', 'escape\\"'], ',', '"', ''));
var_dump(fputcsv($m, ['dep']));
try { fputcsv($m, ['x'], ',,', '"', '\\'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { fputcsv($m, ['x'], ',', '', '\\'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { fputcsv($m, ['x'], ',', '"', 'ab'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(fputcsv($m, [[1]], ',', '"', '\\'));
rewind($m);
var_dump(str_replace("\r", "<CR>", stream_get_contents($m)));

echo "--- fgetcsv\n";
$r = fopen('php://memory', 'w+');
fwrite($r, "a,b,c\n\"q,1\",\"two\nlines\",\"say \"\"hi\"\"\"\n\n  ,  spaced ,\n\"esc \\\" quote\",x\nlast,no newline");
rewind($r);
while (($row = fgetcsv($r, null, ',', '"', '\\')) !== false) var_dump($row);
var_dump(feof($r));
rewind($r);
var_dump(fgetcsv($r, 3, ',', '"', '\\'), fgetcsv($r, 0, ',', '"', '\\'));
rewind($r);
var_dump(fgetcsv($r));
try { fgetcsv($r, -1, ',', '"', '\\'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { fgetcsv($r, null, '', '"', '\\'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
$e2 = fopen('php://memory', 'w+');
fwrite($e2, "\"open quote never closes,\nand more");
rewind($e2);
var_dump(fgetcsv($e2, null, ',', '"', '\\'), fgetcsv($e2, null, ',', '"', '\\'));
$t = fopen('php://memory', 'w+');
fwrite($t, "a;'b;c';d\r\ne;f\r\n");
rewind($t);
var_dump(fgetcsv($t, null, ';', "'", ''), fgetcsv($t, null, ';', "'", ''), fgetcsv($t, null, ';', "'", ''));

echo "--- str_getcsv\n";
var_dump(str_getcsv('a,"b ""c""",d', ',', '"', '\\'), str_getcsv('', ',', '"', '\\'), str_getcsv(' ', ',', '"', '\\'));
var_dump(str_getcsv("x|'y|z'|\"w\"", '|', "'", '\\'), str_getcsv('a,b\\"c,"d\\"e"', ',', '"', '\\'));
var_dump(str_getcsv("one\ntwo", ',', '"', '\\'), str_getcsv('"unterminated', ',', '"', '\\'), str_getcsv('a,b,', ',', '"', '\\'));
var_dump(str_getcsv('dep,recated'));
try { str_getcsv('a', 'ab', '"', '\\'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }

echo "--- round trip\n";
$rt = fopen('php://memory', 'w+');
$rows = [['plain', 'with,comma', "multi\nline", 'quote"inside', ''], ['1', '2', '3'], ["\"\"", ' ', 'é']];
foreach ($rows as $row) fputcsv($rt, $row, ',', '"', '');
rewind($rt);
$back = [];
while (($row = fgetcsv($rt, null, ',', '"', '')) !== false) $back[] = $row;
var_dump($back === $rows);
fclose($rt);
fclose($t);
fclose($e2);
fclose($r);
fclose($m);
