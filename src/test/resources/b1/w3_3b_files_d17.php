<?php
// W3-3b files: Stringable paths, data and CSV fields, __toString callbacks that throw or drop the variable holding
// the stream an argument passes, and what a call that throws leaves written; in a unique directory under
// sys_get_temp_dir().
class P {
    public $s;
    function __construct($s) { $this->s = $s; }
    function __toString(): string { echo "[", $this->s, "]"; return $this->s; }
}
class Boom {
    function __toString(): string { throw new Exception('boom'); }
}
class Dropper {
    function __toString(): string { global $h; $h = null; echo "[dropped]"; return 'kept'; }
}
$home = getcwd();
$dir = tempnam(sys_get_temp_dir(), 'w3b');
unlink($dir);
mkdir($dir);
chdir($dir);

echo "--- Stringable paths\n";
$h = fopen(new P('a.txt'), 'w');
var_dump(fwrite($h, new P('data')), fputs($h, new P('-more')), fclose($h));
var_dump(file_get_contents(new P('a.txt')), file_exists(new P('a.txt')), is_file(new P('a.txt')), filesize(new P('a.txt')));
var_dump(touch(new P('t.txt')), copy(new P('a.txt'), new P('c.txt')), rename(new P('c.txt'), new P('r.txt')));
var_dump(mkdir(new P('sub')), rmdir(new P('sub')), glob(new P('*.txt')), count(scandir(new P('.'))));
var_dump(file(new P('r.txt')), readfile(new P('r.txt')));
echo "\n";
var_dump(unlink(new P('t.txt')), unlink(new P('r.txt')));
try { fopen(new Boom(), 'r'); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
try { file_exists(new Boom()); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
try { rename('a.txt', new Boom()); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
var_dump(file_exists('a.txt'));

echo "--- Stringable data\n";
var_dump(file_put_contents('b.txt', ['x', new P('y'), 2, 'z']), file_get_contents('b.txt'));
var_dump(file_put_contents('o.txt', new P('object')), file_get_contents('o.txt'));
try { file_put_contents('n.txt', new stdClass()); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
var_dump(file_exists('n.txt'));
try { file_put_contents('d.txt', ['1', new Boom(), '3']); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
var_dump(file_get_contents('d.txt'));
try { file_put_contents('e.txt', new Boom()); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
var_dump(file_exists('e.txt'));
$m = fopen('php://memory', 'w+');
try { fwrite($m, new Boom()); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
var_dump(fwrite($m, 'after'), ftell($m));
try { fputcsv($m, ['a', new P('b'), new Boom(), 'd'], ',', '"', ''); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
var_dump(fputcsv($m, [new P('p q'), 1.5], ',', '"', ''), rewind($m), stream_get_contents($m));
var_dump(str_getcsv(new P('a,"b c"'), ',', '"', ''));
try { str_getcsv(new Boom(), ',', '"', ''); } catch (Exception $e) { echo "Exception: ", $e->getMessage(), "\n"; }
fclose($m);

echo "--- an argument holds its stream\n";
$h = fopen('held.txt', 'w');
$copy = $h;
$copy = null;
var_dump(fwrite($h, new Dropper()), $h, file_get_contents('held.txt'));
$h = fopen('held.txt', 'a');
var_dump(fputcsv($h, [new Dropper(), 'x'], ',', '"', ''), $h, file_get_contents('held.txt'));
$h = fopen('php://memory', 'w+');
fwrite($h, 'abc');
var_dump(stream_get_contents($h, -1, 0), fclose($h));

unlink('a.txt');
unlink('b.txt');
unlink('o.txt');
unlink('d.txt');
unlink('n.txt');
unlink('e.txt');
unlink('held.txt');
chdir($home);
var_dump(rmdir($dir));
