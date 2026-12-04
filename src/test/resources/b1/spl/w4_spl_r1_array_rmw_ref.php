<?php
error_reporting(E_ALL & ~E_DEPRECATED);

// P1-1: RMW and by-reference dimension access on ArrayObject and ArrayIterator
$ao = new ArrayObject(['x' => 1, 'nullk' => null]);
echo isset($ao['nullk']) ? 'T' : 'F', "|", $ao->offsetExists('nullk') ? 'T' : 'F', "\n";

$ao['list'] = [];
$ao['list'][] = 10;
$ao['list'][] = 20;
$ao['m']['n'] = 5;
$ao['x']++;
$ao['missing']++;
$ao['y'] ??= 7;
$ao['x'] .= 'z';
unset($ao['m']['n']);
unset($ao['nonexistent']['k']);
$ref = &$ao['x'];
$ref = 'mutated';
unset($ref);
echo $ao['x'], "|", implode(',', $ao['list']), "|", count($ao['m']), "|", $ao['missing'], "|", $ao['y'], "\n";

$ai = new ArrayIterator(['k' => 3]);
$ai['nested'][] = 'a';
$ai['k']++;
$r2 = &$ai['k'];
$r2 = 99;
unset($r2);
echo $ai['k'], "|", $ai['nested'][0], "\n";

// P1-2: foreach by reference on ArrayObject and ArrayIterator
$nums = new ArrayObject([1, 2, 3]);
foreach ($nums as &$n) { $n *= 10; }
unset($n);
echo implode(',', $nums->getArrayCopy()), "\n";

$inums = new ArrayIterator(['a' => 2, 'b' => 4]);
$keys = [];
foreach ($inums as $k => &$v) { $keys[] = $k; $v += 1; }
unset($v);
echo implode(',', $keys), ":", implode(',', $inums->getArrayCopy()), "\n";

class ValIt extends ArrayIterator {
    public function current(): mixed { return parent::current(); }
}
$custom = new ArrayObject([1], 0, ValIt::class);
try {
    foreach ($custom as &$bad) {}
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}

// P2-2 & P2-3: getIterator skips user __construct; live exchangeArray & clone sharing
class NoisyIt extends ArrayIterator {
    public function __construct($a = [], $f = 0) { echo "NOISY!"; parent::__construct($a, $f); }
}
$quiet = new ArrayObject(['p', 'q'], 0, NoisyIt::class);
foreach ($quiet as $item) echo $item;
echo "|";
$liveIt = $quiet->getIterator();
$quiet->exchangeArray(['u', 'v']);
foreach ($liveIt as $item) echo $item;
echo "|";
$ic1 = new ArrayIterator([1]);
$ic2 = clone $ic1;
$ic2[] = 2;
echo count($ic1), count($ic2), "|";
$inner = new ArrayObject(['a' => 1]);
$outer = new ArrayObject($inner);
$outer['b'] = 2;
echo count($inner), ",";
$inner->exchangeArray(['z' => 9]);
echo count($outer), ",", implode('', array_keys($outer->getArrayCopy())), "\n";
