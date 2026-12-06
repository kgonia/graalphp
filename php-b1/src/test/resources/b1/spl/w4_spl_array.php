<?php
error_reporting(E_ALL & ~E_DEPRECATED);
function dump($a) {
    $out = [];
    foreach ($a as $k => $v) $out[] = $k . '=' . $v;
    return implode(',', $out);
}
class Boom {
    public $n;
    function __construct($n) { $this->n = $n; }
    function __destruct() { echo 'd' . $this->n; }
}
class MyArrayObject extends ArrayObject {
    public $pub = 7;
}
class MyIt extends ArrayIterator {
    public function current(): mixed { return 'x' . parent::current(); }
}

$o = new ArrayObject(['a' => 1, 'b' => 2]);
echo 'c=', $o->count(), ' f=', $o->getFlags(), ' ic=', $o->getIteratorClass(), "\n";
$o->append(3);
echo 'app=', dump($o->getArrayCopy()), "\n";
$it = $o->getIterator();
$it['b'] = 9;
echo 'share=', dump($o->getArrayCopy()), "\n";
$a = ['x' => 1];
$o2 = new ArrayObject($a);
$a['y'] = 2;
$o2['z'] = 3;
echo 'cowA=', dump($a), ' cowO=', dump($o2->getArrayCopy()), "\n";

$p = new ArrayObject(['foo' => 1, 'bar' => null], ArrayObject::ARRAY_AS_PROPS);
echo 'foo=', $p->foo, ' isbar=', (int) isset($p->bar), ' isfoo=', (int) isset($p->foo), "\n";
$p->baz = 9;
echo 'props=', dump($p->getArrayCopy()), "\n";
$m = new MyArrayObject(['pub' => 1, 'x' => 2], ArrayObject::ARRAY_AS_PROPS);
echo 'pub=', $m->pub, ' x=', $m->x, ' copy=', dump($m->getArrayCopy()), "\n";

$s = new stdClass();
$s->a = 1;
$s->b = 2;
echo 'obj=', dump((new ArrayObject($s))->getArrayCopy()), "\n";
$old = $o->exchangeArray(['q' => 4]);
echo 'ex=', dump($old), ' now=', dump($o->getArrayCopy()), "\n";

$so = new ArrayObject(['b' => 2, 'a' => 10, 'c' => 1]);
$so->asort();
echo 'asort=', dump($so->getArrayCopy()), "\n";
$so = new ArrayObject(['b' => 2, 'a' => 10, 'c' => 1]);
$so->ksort();
echo 'ksort=', dump($so->getArrayCopy()), "\n";
$so = new ArrayObject(['a10', 'a2', 'a1']);
$so->natsort();
echo 'nat=', dump($so->getArrayCopy()), "\n";
$so = new ArrayObject(['a' => 2, 'b' => 1, 'c' => 2]);
$so->uasort(function ($x, $y) { return $x <=> $y; });
echo 'ua=', dump($so->getArrayCopy()), "\n";

$src = new ArrayObject(['a' => 1]);
$cl = clone $src;
$cl['a'] = 9;
echo 'cl=', dump($src->getArrayCopy()), '/', dump($cl->getArrayCopy()), "\n";
$ai = new ArrayIterator(['p' => 1, 'q' => 2]);
$ai->next();
$aic = clone $ai;
echo 'cit=', $aic->key(), $aic->current(), "\n";
try { $ai->seek(5); } catch (Throwable $e) { echo get_class($e), ' ', $e->getMessage(), "\n"; }
try { (new ArrayObject())->setIteratorClass('stdClass'); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }

$walk = new ArrayObject(['a' => 1]);
$walk->setIteratorClass(MyIt::class);
$buf = [];
foreach ($walk as $k => $v) $buf[] = "$k:$v";
echo 'myit=', implode(',', $buf), "\n";

$cast = new ArrayObject(['foo' => 1]);
echo 'cast0=', dump((array) $cast), "\n";
$cast->setFlags(ArrayObject::STD_PROP_LIST);
echo 'cast1=', dump((array) $cast), "\n";

$live = new ArrayObject();
$live->append(new Boom(1));
unset($live);
echo ".\n";
$it2 = new ArrayIterator([1, 2]);
$buf = [];
foreach ($it2 as $k => $v) $buf[] = "$k:$v";
echo 'fei=', implode(',', $buf), ' cnt=', $it2->count(), "\n";
echo 'std=', ArrayObject::STD_PROP_LIST, ' arr=', ArrayObject::ARRAY_AS_PROPS, ' child=', RecursiveArrayIterator::CHILD_ARRAYS_ONLY, "\n";
