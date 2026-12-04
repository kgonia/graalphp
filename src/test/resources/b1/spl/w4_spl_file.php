<?php
error_reporting(E_ALL & ~E_DEPRECATED);
function norm($path) {
    return str_replace('\\', '/', (string) $path);
}
function rel($root, $path) {
    $path = norm($path);
    $root = norm($root);
    if (substr($path, 0, strlen($root)) === $root) $path = substr($path, strlen($root));
    return ltrim($path, '/');
}
class MyFile extends SplFileInfo {
    public function label() { return 'F:' . $this->getFilename(); }
}

$missing = new SplFileInfo('no-such-spl-file-xyz');
echo 'missFile=', (int) $missing->isFile(), ' real=', var_export($missing->getRealPath(), true), "\n";
echo 'missPath=', $missing->getPath(), ' name=', $missing->getFilename(), ' ext=', $missing->getExtension(), ' str=', $missing, "\n";
try { $missing->getSize(); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
try { $missing->getType(); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
echo 'base=', (new SplFileInfo('dir/a.txt'))->getBasename('.txt'), ' path=', (new SplFileInfo('dir/a.txt'))->getPath(), "\n";
echo 'git=', (new SplFileInfo('.gitignore'))->getExtension(), "\n";

$root = sys_get_temp_dir() . DIRECTORY_SEPARATOR . 'w4spl_fixture';
@unlink($root . DIRECTORY_SEPARATOR . 'a.txt');
@unlink($root . DIRECTORY_SEPARATOR . 'sub' . DIRECTORY_SEPARATOR . 'b.txt');
@unlink($root . DIRECTORY_SEPARATOR . 'sub' . DIRECTORY_SEPARATOR . 'c.txt');
@rmdir($root . DIRECTORY_SEPARATOR . 'sub');
@rmdir($root);
mkdir($root);
mkdir($root . DIRECTORY_SEPARATOR . 'sub');
file_put_contents($root . DIRECTORY_SEPARATOR . 'a.txt', 'hello');
file_put_contents($root . DIRECTORY_SEPARATOR . 'sub' . DIRECTORY_SEPARATOR . 'b.txt', 'xyz');
file_put_contents($root . DIRECTORY_SEPARATOR . 'sub' . DIRECTORY_SEPARATOR . 'c.txt', 'qq');

$info = new SplFileInfo($root . DIRECTORY_SEPARATOR . 'a.txt');
echo 'ext=', $info->getExtension(), ' size=', $info->getSize(), ' type=', $info->getType(), "\n";
echo 'file=', (int) $info->isFile(), ' dir=', (int) $info->isDir(), ' link=', (int) $info->isLink(), "\n";
echo 'rwx=', (int) $info->isReadable(), (int) $info->isWritable(), (int) $info->isExecutable(), "\n";
echo 'times=', (int) ($info->getMTime() > 0), (int) ($info->getATime() > 0), (int) ($info->getCTime() > 0), ' perms=', (int) ($info->getPerms() > 0), "\n";
echo 'rel=', rel($root, $info->getPathname()), ' realbase=', basename(norm($info->getRealPath())), "\n";
echo 'pinfo=', (int) $info->getPathInfo()->isDir(), ' finfo=', get_class($info->getFileInfo()), "\n";
$mine = new MyFile($root . DIRECTORY_SEPARATOR . 'a.txt');
echo 'sub=', $mine->label(), "\n";

$names = [];
foreach (new DirectoryIterator($root) as $ent) $names[] = $ent->getFilename() . ':' . (int) $ent->isDot() . ':' . (int) $ent->isFile();
sort($names);
echo 'di=', implode(',', $names), "\n";

$fs = [];
foreach (new FilesystemIterator($root) as $k => $ent) $fs[] = rel($root, $k) . '=' . rel($root, $ent->getPathname());
sort($fs);
echo 'fs=', implode(',', $fs), "\n";

$rd = new RecursiveIteratorIterator(
    new RecursiveDirectoryIterator($root, FilesystemIterator::SKIP_DOTS),
    RecursiveIteratorIterator::LEAVES_ONLY
);
$leaves = [];
foreach ($rd as $k => $ent) $leaves[] = rel($root, (string) $ent) . ':' . $ent->getSize();
sort($leaves);
echo 'rd=', implode(',', $leaves), "\n";
echo 'flags=', FilesystemIterator::SKIP_DOTS, ',', FilesystemIterator::CURRENT_AS_PATHNAME, ',', FilesystemIterator::KEY_AS_FILENAME, ',', FilesystemIterator::UNIX_PATHS, ',', FilesystemIterator::FOLLOW_SYMLINKS, "\n";

unlink($root . DIRECTORY_SEPARATOR . 'a.txt');
unlink($root . DIRECTORY_SEPARATOR . 'sub' . DIRECTORY_SEPARATOR . 'b.txt');
unlink($root . DIRECTORY_SEPARATOR . 'sub' . DIRECTORY_SEPARATOR . 'c.txt');
rmdir($root . DIRECTORY_SEPARATOR . 'sub');
rmdir($root);
