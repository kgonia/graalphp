<?php
error_reporting(E_ALL & ~E_DEPRECATED);
class Boom {
    public $n;
    function __construct($n) { $this->n = $n; }
    function __destruct() { echo 'd' . $this->n; }
}
$l = new SplDoublyLinkedList();
echo 'mode=', $l->getIteratorMode(), ' empty=', (int) $l->isEmpty(), "\n";
$l->push('a');
$l->push('c');
$l->add(1, 'b');
echo 'add=', $l[0], $l[1], $l[2], ' top=', $l->top(), ' bot=', $l->bottom(), ' c=', $l->count(), "\n";
$l->rewind();
echo 'prev=', $l->current();
$l->next();
echo $l->current();
$l->prev();
echo $l->current(), "\n";
$buf = [];
foreach ($l as $k => $v) $buf[] = "$k:$v";
echo 'fifo=', implode(',', $buf), "\n";
$l->setIteratorMode(SplDoublyLinkedList::IT_MODE_LIFO);
$buf = [];
foreach ($l as $k => $v) $buf[] = "$k:$v";
echo 'lifo=', implode(',', $buf), "\n";
$l->setIteratorMode(SplDoublyLinkedList::IT_MODE_FIFO | SplDoublyLinkedList::IT_MODE_DELETE);
$buf = [];
foreach ($l as $k => $v) $buf[] = "$k:$v";
echo 'del=', implode(',', $buf), ' left=', $l->count(), "\n";
try { $l->pop(); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
try { (new SplDoublyLinkedList())[0]; } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
try { (new SplDoublyLinkedList())->shift(); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
try { (new SplDoublyLinkedList())->top(); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }

$s = new SplStack();
$s->push(1);
$s->push(2);
$s->push(3);
echo 'smode=', $s->getIteratorMode(), ' o0=', $s[0], ' o2=', $s[2], ' top=', $s->top(), "\n";
$buf = [];
foreach ($s as $k => $v) $buf[] = "$k:$v";
echo 'siter=', implode(',', $buf), ' left=', $s->count(), "\n";
echo 'pop=', $s->pop(), "\n";

$q = new SplQueue();
$q->enqueue('a');
$q->enqueue('b');
echo 'qmode=', $q->getIteratorMode(), ' deq=', $q->dequeue(), ' top=', $q->top(), "\n";

$a = new stdClass();
$b = new stdClass();
$c = new stdClass();
$st = new SplObjectStorage();
$st[$a] = 'A';
$st[$b] = 'B';
$st[$a] = 'A2';
echo 'cnt=', $st->count(), ' has=', (int) $st->offsetExists($a), ' off=', $st[$a], "\n";
$buf = [];
foreach ($st as $k => $v) $buf[] = $k . ':' . $st->getInfo();
echo 'iter=', implode(',', $buf), "\n";
$st->rewind();
$st->seek(1);
echo 'seek=', $st->getInfo(), ' key=', $st->key(), "\n";
try { $st->seek(5); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
try { $st->offsetGet(new stdClass()); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
$o2 = new SplObjectStorage();
$o2[$b] = 'x';
$o2->addAll($st);
echo 'addall=', $o2->count(), "\n";
$st->removeAll($o2);
echo 'rem=', $st->count(), "\n";
$keep = new SplObjectStorage();
$keep[$a] = 'A2';
$o2->removeAllExcept($keep);
echo 'except=', $o2->count(), ' a=', (int) $o2->offsetExists($a), "\n";

$box = new SplDoublyLinkedList();
$box->push(new Boom(4));
unset($box);
echo ".\n";
echo 'L=', SplDoublyLinkedList::IT_MODE_LIFO, ' D=', SplDoublyLinkedList::IT_MODE_DELETE, "\n";
