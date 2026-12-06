<?php
error_reporting(E_ALL & ~E_DEPRECATED);
class D {
    public function __construct(public string $n) {}
    public function __destruct() { echo "~{$this->n} "; }
}
class HS extends SplObjectStorage {
    public function getHash(object $o): string {
        return get_class($o) . (property_exists($o, 'n') ? $o->n : '');
    }
}

// P0-1: subclass getHash with temporaries (no over-release / UAF)
echo "P0-1a:";
$h = new HS();
$h->attach(new D('hs1'));
$h[new D('hs2')] = 'v2';
$hasMiss = isset($h[new D('miss')]);
echo count($h), "|", (int)$h->contains(new D('hs1')), "|", (int)$hasMiss, "|";
$h = null;
echo "\n";

// Collision keeps first stored object; detach rewinds while offsetUnset preserves relative pos
class ClassHash extends SplObjectStorage {
    public function getHash(object $o): string { return get_class($o); }
}
echo "P0-1b:";
$ch = new ClassHash();
$ch[new D('first')] = 1;
$ch[new D('second')] = 2;
$probed = $ch[new D('probe')];
echo "|", count($ch), ",", $probed, "|";
$ch = null;
echo "\n";

$s1 = new SplObjectStorage();
$s2 = new SplObjectStorage();
for ($i = 0; $i < 4; $i++) { $o = (object)['i' => $i]; $s1[$o] = null; $s2[$o] = null; }
foreach ($s1 as $o) { echo $o->i; $s1->detach($o); }
echo "|";
foreach ($s2 as $o) { echo $o->i; unset($s2[$o]); }
echo "\n";

// P0-2: IT_MODE_DELETE releases elements as next() advances + tail-to-head free order
echo "P0-2-fifo:";
$q = new SplQueue();
$q->enqueue(new D('q1'));
$q->enqueue(new D('q2'));
$q->enqueue(new D('q3'));
$q->setIteratorMode(SplDoublyLinkedList::IT_MODE_DELETE);
foreach ($q as $k => $v) { echo "[$k:{$v->n}]"; }
unset($v);
echo "c=", count($q), "|\n";

echo "P0-2-lifo:";
$st = new SplStack();
$st->push(new D('s1'));
$st->push(new D('s2'));
$st->setIteratorMode(SplDoublyLinkedList::IT_MODE_LIFO | SplDoublyLinkedList::IT_MODE_DELETE);
foreach ($st as $k => $v) { echo "[$k:{$v->n}]"; }
unset($v);
echo "c=", count($st), "|\n";

echo "P0-2-manual:";
$dl = new SplDoublyLinkedList();
$dl->push(new D('m1'));
$dl->push(new D('m2'));
echo "mode=", $dl->setIteratorMode(SplDoublyLinkedList::IT_MODE_DELETE), " ";
$dl->rewind();
echo $dl->current()->n;
$dl->next();
echo "|", $dl->current()->n, "|";
$dl = null;
echo "\n";

echo "order:";
$ord = new SplDoublyLinkedList();
$ord->push(new D('f1'));
$ord->push(new D('f2'));
$ord->push(new D('f3'));
$ord = null;
echo "|\n";

$stk = new SplStack();
$stk->push(1);
$stk->push(2);
$stk->add(0, 'a');
$stk->add(count($stk), 'z');
foreach ($stk as $v) echo $v;
echo "|";
try { $stk->setIteratorMode(SplDoublyLinkedList::IT_MODE_FIFO); } catch (RuntimeException $e) { echo $e->getMessage(); }
echo "\n";

$nest = new SplDoublyLinkedList();
$nest->push(1);
$nest->push(2);
foreach ($nest as $x) foreach ($nest as $y) echo "$x$y ";
echo "\n";

// P0-3: Object-backed ArrayObject write-through (no frozen literal IllegalStateException)
$backing = new stdClass();
$backing->p = 1;
$w = new ArrayObject($backing);
$w['q'] = 2;
$w['arr'] = [];
$w['arr'][] = 9;
unset($w['p']);
echo "P0-3:", $backing->q, ",", $backing->arr[0], ",", (int)isset($backing->p), ",", count($w), "\n";
