<?php
error_reporting(E_ALL & ~E_DEPRECATED);
class MyFilter extends FilterIterator {
    public function accept(): bool { return $this->current() % 2 === 0; }
}
class MyAO extends ArrayObject {
}
$n = 0;
foreach (new EmptyIterator() as $v) $n++;
echo "empty=$n\n";
try { (new EmptyIterator())->current(); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
try { (new EmptyIterator())->key(); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }

$ii = new IteratorIterator(new MyAO(['a' => 1, 'b' => 2]));
$buf = [];
foreach ($ii as $k => $v) $buf[] = "$k:$v";
echo 'ii=', implode(',', $buf), ' inner=', get_class($ii->getInnerIterator()), "\n";

$f = new MyFilter(new ArrayIterator([1, 2, 3, 4]));
$buf = [];
foreach ($f as $k => $v) $buf[] = "$k:$v";
echo 'filt=', implode(',', $buf), "\n";

$cb = new CallbackFilterIterator(new ArrayIterator(['a' => 1, 'b' => 2, 'c' => 3]), function ($v, $k, $i) {
    return $v > 1;
});
$buf = [];
foreach ($cb as $k => $v) $buf[] = "$k:$v";
echo 'cb=', implode(',', $buf), "\n";

$ap = new AppendIterator();
$ap->append(new ArrayIterator([1, 2]));
$ap->append(new ArrayIterator(['a' => 'x']));
$buf = [];
foreach ($ap as $k => $v) $buf[] = "$k:$v";
echo 'app=', implode(',', $buf), "\n";

$lim = new LimitIterator(new ArrayIterator(['a', 'b', 'c', 'd', 'e']), 1, 2);
$buf = [];
foreach ($lim as $k => $v) $buf[] = "$k:$v";
echo 'lim=', implode(',', $buf), "\n";

$tree = ['a' => ['b' => 1, 'c' => ['d' => 2]], 'e' => 3];
foreach ([RecursiveIteratorIterator::LEAVES_ONLY, RecursiveIteratorIterator::SELF_FIRST, RecursiveIteratorIterator::CHILD_FIRST] as $m) {
    $it = new RecursiveIteratorIterator(new RecursiveArrayIterator($tree), $m);
    $buf = [];
    foreach ($it as $k => $v) $buf[] = $it->getDepth() . ":$k:" . (is_array($v) ? 'A' : $v);
    echo "m$m=", implode('|', $buf), "\n";
}
$deep = new RecursiveIteratorIterator(new RecursiveArrayIterator(['a' => ['b' => ['c' => 1]]]));
echo 'max0=', var_export($deep->getMaxDepth(), true), "\n";
$deep->setMaxDepth(1);
$buf = [];
foreach ($deep as $k => $v) $buf[] = $deep->getDepth() . ":$k:" . (is_array($v) ? 'A' : $v);
echo 'max1=', implode('|', $buf), ' depth=', var_export($deep->getMaxDepth(), true), "\n";
$r = new RecursiveArrayIterator(['a' => [1, 2], 'b' => 3]);
$r->rewind();
echo 'has0=', (int) $r->hasChildren(), "\n";
$ch = $r->getChildren();
$buf = [];
foreach ($ch as $k => $v) $buf[] = "$k:$v";
echo 'ch=', implode(',', $buf), "\n";
$r->next();
echo 'has1=', (int) $r->hasChildren(), "\n";
echo 'modes=', RecursiveIteratorIterator::LEAVES_ONLY, ',', RecursiveIteratorIterator::SELF_FIRST, ',', RecursiveIteratorIterator::CHILD_FIRST, ',', RecursiveIteratorIterator::CATCH_GET_CHILD, "\n";
