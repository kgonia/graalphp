<?php
// W3-3b files: whole-file reads and writes, stat and the is_* tests, directories, scandir, opendir, glob, path
// helpers, mkdir/rmdir/unlink/rename/copy/touch/chmod, in a unique directory under sys_get_temp_dir().
$home = getcwd();
$dir = tempnam(sys_get_temp_dir(), 'w3b');
var_dump(strpos($dir, 'w3b') !== false, is_file($dir), filesize($dir));
unlink($dir);
var_dump(file_exists($dir), mkdir($dir), is_dir($dir), chdir($dir), realpath(getcwd()) === realpath($dir));
var_dump(realpath('.') === realpath($dir), realpath('missing'), realpath('') === realpath('.'), sys_get_temp_dir() !== '');

echo "--- file_put_contents, file_get_contents, file, readfile\n";
var_dump(file_put_contents('f.txt', "alpha\nbeta\r\n\ngamma"), file_put_contents('f.txt', "\ndelta", FILE_APPEND));
var_dump(file_put_contents('arr.txt', ['a', 1, 2.5, true, null, 'z']), file_get_contents('arr.txt'));
$src = fopen('php://memory', 'w+');
fwrite($src, "from a stream");
rewind($src);
var_dump(file_put_contents('stream.txt', $src), file_get_contents('stream.txt'));
fclose($src);
var_dump(file_put_contents('empty.txt', ''), filesize('empty.txt'), file_get_contents('empty.txt'), file('empty.txt'));
// a CR shown as <CR> (the stored output has no CR byte)
function cr($v) { return is_array($v) ? array_map('cr', $v) : (is_string($v) ? str_replace("\r", '<CR>', $v) : $v); }
var_dump(cr(file_get_contents('f.txt', false, null, 6)), cr(file_get_contents('f.txt', false, null, 6, 4)),
    cr(file_get_contents('f.txt', false, null, -5)), cr(file_get_contents('f.txt', false, null, 0, 0)));
var_dump(cr(file('f.txt')), cr(file('f.txt', FILE_IGNORE_NEW_LINES)),
    cr(file('f.txt', FILE_IGNORE_NEW_LINES | FILE_SKIP_EMPTY_LINES)), cr(file('f.txt', FILE_SKIP_EMPTY_LINES)));
var_dump(readfile('stream.txt'));
echo "\n";
var_dump(md5_file('stream.txt') === md5('from a stream'), sha1_file('stream.txt') === sha1('from a stream'));

echo "--- stat and the tests\n";
var_dump(filesize('f.txt'), is_file('f.txt'), is_dir('f.txt'), is_link('f.txt'), file_exists('f.txt'),
    is_readable('f.txt'), is_writable('f.txt'), is_writeable('f.txt'), filetype('f.txt'), filetype('.'));
var_dump(fileperms('f.txt') & 0170000, fileperms('.') & 0170000, filemtime('f.txt') > 1000000000,
    fileatime('f.txt') > 1000000000, filectime('f.txt') > 1000000000);
$st = stat('f.txt');
var_dump(count($st), $st['size'], $st[7], $st['mode'] & 0170000, $st['nlink'], array_keys(lstat('f.txt')) === array_keys($st));
clearstatcache();
clearstatcache(true, 'f.txt');
var_dump(is_file('missing'), is_dir('missing'), file_exists('missing'), is_readable('missing'), is_writable('missing'),
    is_executable('missing'), is_link('missing'));

echo "--- touch\n";
var_dump(touch('t.txt'), file_exists('t.txt'), filesize('t.txt'));
var_dump(touch('t.txt', 1000000000), filemtime('t.txt'), fileatime('t.txt'));
var_dump(touch('t.txt', 1200000000, 1100000000), filemtime('t.txt'), fileatime('t.txt'));
$before = filemtime('t.txt');
var_dump(touch('t.txt'), filemtime('t.txt') >= $before - 2);
var_dump(chmod('t.txt', 0644), is_readable('t.txt'));

echo "--- mkdir, rmdir, rename, copy, unlink\n";
var_dump(mkdir('d1'), mkdir('d1/d2/d3', 0777, true), is_dir('d1/d2/d3'), mkdir('d1/d2', 0777, true));
var_dump(file_put_contents('d1/d2/inner.txt', 'inner'), copy('d1/d2/inner.txt', 'copied.txt'), file_get_contents('copied.txt'));
var_dump(copy('copied.txt', 'copied.txt'), copy('f.txt', 'copied.txt'), filesize('copied.txt') === filesize('f.txt'));
var_dump(rename('copied.txt', 'renamed.txt'), file_exists('copied.txt'), file_exists('renamed.txt'));
var_dump(rename('renamed.txt', 'd1/moved.txt'), file_exists('d1/moved.txt'), rename('d1/moved.txt', 't.txt'), filesize('t.txt'));
var_dump(rename('d1/d2/d3', 'd3moved'), is_dir('d3moved'), rmdir('d3moved'), is_dir('d3moved'));
var_dump(unlink('d1/d2/inner.txt'), rmdir('d1/d2'), rmdir('d1'), file_exists('d1'));

echo "--- scandir, opendir, readdir, glob\n";
mkdir('g');
foreach (['b.php', 'a.txt', 'c.txt', '.hidden', 'B.md'] as $name) file_put_contents("g/$name", $name);
mkdir('g/sub');
mkdir('g/sub2');
file_put_contents('g/sub/x.txt', 'x');
var_dump(scandir('g'), scandir('g', SCANDIR_SORT_DESCENDING), count(scandir('g', SCANDIR_SORT_NONE)));
$d = opendir('g');
var_dump(get_resource_type($d));
$seen = [];
while (($entry = readdir($d)) !== false) $seen[] = $entry;
sort($seen);
var_dump($seen, readdir($d));
rewinddir($d);
var_dump(readdir($d) !== false);
closedir($d);
var_dump(is_resource($d), get_resource_type($d));
var_dump(glob('g/*'), glob('g/*.txt'), glob('g/[ab]*'), glob('g/?.php'), glob('g/*', GLOB_ONLYDIR), glob('g/*', GLOB_MARK));
var_dump(glob('g/{c,a}*', GLOB_BRACE), glob('g/*/*.txt'), glob('g/nomatch*'), glob('g/nomatch*', GLOB_NOCHECK), glob('g/.h*'));
var_dump(count(glob('g/*', GLOB_NOSORT)), glob('g/b.php'), glob('nothing'));

echo "--- path helpers\n";
var_dump(dirname('/a/b/c.txt'), dirname('/a/b/c.txt', 2), dirname('c.txt'), dirname('/'), basename('/a/b/c.txt', '.txt'));
var_dump(pathinfo('/a/b/c.tar.gz'), pathinfo('g/a.txt', PATHINFO_EXTENSION), pathinfo('noext', PATHINFO_FILENAME));
var_dump(disk_free_space('.') > 0, is_float(disk_free_space('.')));

echo "--- cleanup\n";
foreach (glob('g/*/*') as $name) unlink($name);
foreach (['g/sub', 'g/sub2'] as $name) rmdir($name);
foreach (scandir('g') as $name) if ($name !== '.' && $name !== '..') unlink("g/$name");
rmdir('g');
foreach (['f.txt', 'arr.txt', 'stream.txt', 'empty.txt', 't.txt'] as $name) unlink($name);
var_dump(scandir('.'));
chdir($home);
var_dump(rmdir($dir), file_exists($dir));
