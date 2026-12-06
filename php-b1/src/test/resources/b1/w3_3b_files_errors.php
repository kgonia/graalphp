<?php
// W3-3b files: the warnings, notices and errors of the file and stream functions (failed opens, wrong directions,
// argument errors, file system failures with their strerror), and php://temp's limits, in a unique directory under
// sys_get_temp_dir().
$home = getcwd();
$dir = tempnam(sys_get_temp_dir(), 'w3b');
unlink($dir);
mkdir($dir);
chdir($dir);
file_put_contents('f.txt', "line1\nline2\n");
mkdir('d');

echo "--- opening\n";
var_dump(fopen('missing.txt', 'r'), fopen('f.txt', 'q'), fopen('f.txt', 'x'), fopen('missing/f.txt', 'w'));
try { fopen('', 'r'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { fopen("f\0.txt", 'r'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { file_get_contents(''); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(fopen('php://nothing', 'r'));
var_dump(file_get_contents('missing.txt'), file('missing.txt'), readfile('missing.txt'));
try { file_get_contents('f.txt', false, null, 0, -1); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(file_get_contents('f.txt', false, null, 100), file_get_contents('f.txt', false, null, -100));
var_dump(file_put_contents('d', 'x'), file_put_contents('missing/x.txt', 'x'));
try { file('f.txt', 99); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }

echo "--- the wrong direction and bad arguments\n";
$r = fopen('f.txt', 'r');
var_dump(fwrite($r, 'x'), fputs($r, 'xy'), fwrite($r, ''));
$w = fopen('w.txt', 'w');
var_dump(fread($w, 10), fgets($w), fgetc($w), feof($w));
try { fread($r, 0); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { fgets($r, 0); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(fwrite($w, 'abc', -1), fwrite($w, 'abc', 0), fwrite($w, 'abc', 2), fwrite($w, 'abc', 10));
var_dump(fseek($r, -5), ftell($r), fseek($r, 0, 99), fseek($r, 3), ftell($r), fseek($r, 100), ftell($r), feof($r));
var_dump(ftruncate($r, 0), filesize('f.txt'));
try { ftruncate($w, -1); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
$out = fopen('php://output', 'w');
var_dump(ftruncate($out, 0), fseek($out, 0), ftell($out));
var_dump(stream_get_contents($out, -1, 5));
try { stream_get_contents($r, -2); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { flock($r, 4); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
$m = fopen('php://memory', 'r');
var_dump(flock($m, LOCK_SH), fwrite($m, 'x'), fread($m, 5), feof($m));
fclose($r);
fclose($w);
fclose($out);
fclose($m);

echo "--- the file system\n";
var_dump(mkdir('d'), mkdir('x/y/z'), rmdir('missing'));
file_put_contents('d/in.txt', 'x');
var_dump(rmdir('d'), rmdir('f.txt'), unlink('missing'), unlink('d'));
var_dump(rename('missing', 'x'), rename('f.txt', 'd'), rename('d', 'f.txt'), file_exists('d'), file_exists('f.txt'));
var_dump(copy('missing', 'x'), copy('f.txt', 'missing/x'), copy('d', 'x'), file_exists('x'));
var_dump(touch('missing/x'), chmod('missing', 0644), chdir('missing'), chdir('f.txt'));
var_dump(filesize('missing'), filemtime('missing'), fileperms('missing'), filetype('missing'), stat('missing'), lstat('missing'));
var_dump(filesize(''), file_exists(''), is_file(''), is_dir("f\0.txt"), file_exists("f\0.txt"));
try { filesize("f\0.txt"); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(scandir('missing'), scandir('f.txt'), opendir('missing'), opendir('f.txt'));
try { scandir(''); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { opendir(''); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { mkdir(''); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(glob('missing/*'), realpath('missing/x'));
try { realpath("f\0"); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(fopen('d', 'w'), fopen('d', 'r+'), fopen('d', 'a'), fopen('d', 'x'), fopen('d', 'c+'));
var_dump(fopen('Foo-Bar://x', 'r'), file_get_contents('nowrapper://x'));

echo "--- a trailing slash names a directory\n";
var_dump(file_exists('f.txt/'), is_file('f.txt/'), is_readable('f.txt/'), file_exists('d/'), is_dir('d/'), filesize('f.txt/'));
var_dump(fopen('f.txt/', 'r'), fopen('new/', 'w'), fopen('missing/', 'r'), file_get_contents('f.txt/'), realpath('f.txt/'));
var_dump(mkdir('f.txt/'), unlink('f.txt/'), rmdir('f.txt/'), rename('f.txt', 'moved/'), rename('f.txt/', 'moved'), copy('f.txt', 'new/'));
var_dump(touch('f.txt/'), chmod('f.txt/', 0644), scandir('f.txt/'), is_dir('d/') && count(scandir('d/')), file_exists('f.txt'));
$tmp = tempnam('missing', 'p');
var_dump(is_string($tmp), file_exists($tmp), strpos($tmp, realpath(sys_get_temp_dir())) === 0);
unlink($tmp);

echo "--- the last opened directory\n";
try { readdir(); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
$h = opendir('d');
$names = [];
while (($name = readdir()) !== false) $names[] = $name;
sort($names);
var_dump($names);
rewinddir();
var_dump(readdir(null) !== false);
closedir();
try { readdir(); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
var_dump(is_resource($h));

echo "--- php://temp\n";
$t = fopen('php://temp/maxmemory:4', 'w+');
$id = get_resource_id($t);
var_dump(fwrite($t, 'ab'), get_resource_id(fopen('php://memory', 'r')) - $id);
var_dump(fwrite($t, 'cd'), get_resource_id(fopen('php://memory', 'r')) - $id);
var_dump(fwrite($t, 'ef'), get_resource_id(fopen('php://memory', 'r')) - $id, rewind($t), stream_get_contents($t));
$ro = fopen('php://temp/maxmemory:0', 'r');
var_dump(fwrite($ro, 'x'), rewind($ro), fread($ro, 5), stream_get_meta_data($ro)['mode']);
$rw = fopen('php://temp', 'r');
var_dump(fwrite($rw, 'x'), fread($rw, 5));
try { fopen('php://temp/maxmemory:-1', 'r'); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
$odd = fopen('php://TEMPorary', 'r+');
var_dump(fwrite($odd, 'odd'), stream_get_meta_data($odd)['stream_type'], stream_get_meta_data($odd)['uri']);
$big = fopen('php://temp', 'w+');
$id = get_resource_id($big);
var_dump(fwrite($big, str_repeat('x', 2 * 1024 * 1024 - 1)), get_resource_id(fopen('php://memory', 'r')) - $id);
var_dump(fwrite($big, 'y'), get_resource_id(fopen('php://memory', 'r')) - $id, ftell($big), fseek($big, -5, SEEK_END), fread($big, 10));
var_dump(fseek($big, -3 * 1024 * 1024, SEEK_END), ftell($big));

echo "--- contexts\n";
try { stream_context_set_option(stream_context_create(), 'http', null, 1); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
try { stream_context_create(['http' => 'x']); } catch (ValueError $e) { echo "ValueError: ", $e->getMessage(), "\n"; }
var_dump(stream_context_set_option(stream_context_create(), ['http' => ['method' => 'POST']]));
try { fopen('f.txt', 'r', false, fopen('php://memory', 'r')); } catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }

unlink('d/in.txt');
rmdir('d');
unlink('f.txt');
unlink('w.txt');
chdir($home);
var_dump(rmdir($dir));
