<?php
error_reporting(E_ALL & ~E_DEPRECATED);

// P1-6: RecursiveIteratorIterator hooks, CATCH_GET_CHILD, inner iterator, and forwarding
class TraceRII extends RecursiveIteratorIterator {
    public function beginIteration(): void { echo "<B>"; }
    public function endIteration(): void { echo "<E>"; }
    public function beginChildren(): void { echo "<"; }
    public function endChildren(): void { echo ">"; }
    public function nextElement(): void { echo "."; }
    public function callHasChildren(): bool { echo "?"; return parent::callHasChildren(); }
    public function callGetChildren(): ?RecursiveIterator { echo "!"; return parent::callGetChildren(); }
}
foreach ([RecursiveIteratorIterator::LEAVES_ONLY, RecursiveIteratorIterator::SELF_FIRST, RecursiveIteratorIterator::CHILD_FIRST] as $m) {
    foreach (new TraceRII(new RecursiveArrayIterator([1, [2, [3]], 4]), $m) as $v) {
        echo is_array($v) ? 'A' : $v;
    }
    echo "\n";
}
foreach (new TraceRII(new RecursiveArrayIterator([])) as $v) echo $v;
echo "\n";

class ThrowChild extends RecursiveArrayIterator {
    public function getChildren(): ?RecursiveArrayIterator { throw new RuntimeException('boom'); }
    public function tag(string $p): string { return $p . ':' . $this->key(); }
}
foreach (new RecursiveIteratorIterator(new ThrowChild([1, [2], 3]), RecursiveIteratorIterator::LEAVES_ONLY, RecursiveIteratorIterator::CATCH_GET_CHILD) as $v) echo $v;
echo "|";
foreach (new RecursiveIteratorIterator(new ThrowChild([1, [2], 3]), RecursiveIteratorIterator::SELF_FIRST, RecursiveIteratorIterator::CATCH_GET_CHILD) as $v) echo is_array($v) ? 'A' : $v;
echo "\n";

$rii = new RecursiveIteratorIterator(new ThrowChild(['top' => 'val']));
$rii->rewind();
echo $rii->tag('fwd'), "|";
try { $rii->setMaxDepth(-2); } catch (ValueError $e) { echo $e->getMessage(); }
echo "\n";

$li = new LimitIterator(new ArrayIterator(['a', 'b', 'c', 'd']), 1, 2);
$li->rewind();
echo $li->getPosition(), ":", $li->seek(2), ":", $li->current(), "|";
$ii = new IteratorIterator(new ArrayIterator([10, 20, 30]));
echo $ii->count(), "|";
$ap = new AppendIterator();
$ap->append(new ArrayIterator([7]));
$ap->rewind();
echo $ap->getIteratorIndex(), ":", $ap->getArrayIterator()->count(), "\n";

// P1-5: DirectoryIterator key() & __toString(), RecursiveDirectoryIterator getSubPath/getSubPathname
$base = str_replace('\\', '/', sys_get_temp_dir()) . '/w4_spl_r1_dir';
@unlink("$base/sub/c.php");
@rmdir("$base/sub");
@unlink("$base/a.txt");
@rmdir($base);
mkdir($base);
mkdir("$base/sub");
file_put_contents("$base/a.txt", "hi");
file_put_contents("$base/sub/c.php", "<?php");

$trail = new SplFileInfo("$base/sub/");
echo $trail->getFilename(), "|", (new SplFileInfo('bare.txt'))->getPathInfo()->getPathname(), "\n";

$diRows = [];
$di = new DirectoryIterator($base);
foreach ($di as $k => $f) {
    $diRows[] = (is_int($k) ? 'i' : 's') . ':' . $f->getFilename() . ':' . (string)$f;
}
sort($diRows);
echo implode(',', $diRows), "|eof=", var_export($di->getFilename(), true), "\n";

$fs = new FilesystemIterator($base, FilesystemIterator::SKIP_DOTS | FilesystemIterator::UNIX_PATHS);
echo "flags=", $fs->getFlags(), "|";
$fs->rewind();
echo (string)$fs !== '' ? 'ok' : 'bad', "\n";

$rd = new RecursiveIteratorIterator(
    new RecursiveDirectoryIterator($base, FilesystemIterator::SKIP_DOTS | FilesystemIterator::UNIX_PATHS)
);
$subRows = [];
foreach ($rd as $p => $f) {
    $subRows[] = $rd->getSubPathname() . '@' . $rd->getSubPath();
}
sort($subRows);
echo implode(',', $subRows), "\n";

try { new DirectoryIterator(""); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
try { new DirectoryIterator("$base/missing_dir"); } catch (UnexpectedValueException $e) {
    echo str_replace($base, 'BASE', $e->getMessage()), "\n";
}

unlink("$base/sub/c.php");
rmdir("$base/sub");
unlink("$base/a.txt");
rmdir($base);
