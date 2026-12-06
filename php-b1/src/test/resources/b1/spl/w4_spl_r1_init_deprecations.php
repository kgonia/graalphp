<?php
error_reporting(E_ALL);

// P1-3: Subclasses that do not call parent::__construct()
class SubAO extends ArrayObject { public function __construct() {} }
class SubAI extends ArrayIterator { public function __construct() {} }
class SubOS extends SplObjectStorage { public function __construct() {} }
class SubSt extends SplStack { public function __construct() {} }
class SubQu extends SplQueue { public function __construct() {} }
class SubFI extends SplFileInfo { public function __construct() {} }
class SubDI extends DirectoryIterator { public function __construct() {} }
class SubII extends IteratorIterator { public function __construct() {} }
class SubRII extends RecursiveIteratorIterator { public function __construct() {} }

$ao = new SubAO(); $ao['k'] = 1;
$ai = new SubAI();
$os = new SubOS(); $os[new stdClass()] = 'v';
$st = new SubSt(); $st->push('a'); $st->push('b');
$qu = new SubQu(); $qu->enqueue('x'); $qu->enqueue('y');
$fi = new SubFI();
$di = new SubDI();
echo count($ao), ",", (int)$ai->valid(), ",", count($os), ",", $st->top(), ",", $qu->dequeue(), ",", $fi->getPathname(), ",", $di->getPathname(), "\n";

try { $di->valid(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { (new SubII())->valid(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { (new SubRII())->valid(); } catch (Error $e) { echo $e->getMessage(), "\n"; }

// P1-4: PHP 8.5 deprecations & P2-4 error wording
$s = new SplObjectStorage();
$o = new stdClass();
$s->attach($o, 'inf');
echo (int)$s->contains($o), "\n";
$s->detach($o);
try { $s->attach('bad'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }

$backing = new stdClass();
$backing->a = 1;
$w = new ArrayObject($backing);
$wi = new ArrayIterator($backing);
$w->exchangeArray($backing);

$sort = new ArrayObject([3, 1, 2]);
$sort->uasort(fn($x, $y) => $x > $y);
echo implode(',', $sort->getArrayCopy()), "\n";

$dyn = new ArrayObject(['a' => 1]);
$dyn->extra = 42;
echo $dyn->extra, "\n";

try { new ArrayObject(5); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { (new SplQueue())[9]; } catch (OutOfRangeException $e) { echo $e->getMessage(), "\n"; }
