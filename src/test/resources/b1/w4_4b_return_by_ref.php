<?php

$g = 10;
function &getGlobalRef(): int {
    global $g;
    return $g;
}

function &forwardRef(): int {
    return getGlobalRef();
}

function &returnNonVar(): int {
    return 123;
}

function nonRefCall(): int {
    return 456;
}

function &returnNonRefCall(): int {
    return nonRefCall();
}

function &fallthroughRef() {
}

// Bind by ref vs read by value
$r = &getGlobalRef();
$r = 20;
var_dump($g, $r);

$v = getGlobalRef();
$v = 999;
var_dump($g, $v);

// Forwarding return by ref
$fr = &forwardRef();
$fr = 30;
var_dump($g);

// Notice on returning non-variable / non-ref call (both ref caller and value caller)
$n1 = &returnNonVar();
$n2 = returnNonVar();
$n3 = &returnNonRefCall();
$n4 = returnNonRefCall();
$n5 = &fallthroughRef();
var_dump($n1, $n2, $n3, $n4, $n5);

// Methods, static methods, closures, arrow functions returning by ref
class RefBox {
    public int $val = 1;
    public static int $sval = 2;

    public function &getVal(): int {
        return $this->val;
    }

    public static function &getSval(): int {
        return self::$sval;
    }
}

$rb = new RefBox();
$mr = &$rb->getVal();
$mr = 11;
var_dump($rb->val);

$sr = &RefBox::getSval();
$sr = 22;
var_dump(RefBox::$sval);

$cv = 50;
$cl = function &() use (&$cv): int { return $cv; };
$cr = &$cl();
$cr = 55;
var_dump($cv);

$af = fn &(): int => $rb->val;
$ar = &$af();
$ar = 66;
var_dump($rb->val);

// ArrayAccess with &offsetGet allows indirect modification ($box['a']['b'] = 42)
class RefMap implements ArrayAccess {
    private array $data = [];
    public function offsetExists(mixed $offset): bool { return isset($this->data[$offset]); }
    public function &offsetGet(mixed $offset): mixed { return $this->data[$offset]; }
    public function offsetSet(mixed $offset, mixed $value): void { $this->data[$offset] = $value; }
    public function offsetUnset(mixed $offset): void { unset($this->data[$offset]); }
    public function dump(): array { return $this->data; }
}

$map = new RefMap();
$map['a'] = ['b' => 1];
$map['a']['b'] = 42;
$slot = &$map['a'];
$slot['c'] = 99;
var_dump($map->dump());

// Inheritance covariance: child &m() overriding parent m() is legal
class ParentVal {
    public function m(): int { return 1; }
}
class ChildRef extends ParentVal {
    public int $x = 7;
    public function &m(): int { return $this->x; }
}
$ch = new ChildRef();
$cr2 = &$ch->m();
$cr2 = 8;
var_dump($ch->x);

// Generator interacting with W4-4b features
enum Step: int { case One = 1; case Two = 2; }
function genCombo(BoxForGen $b = new BoxForGen(2)): Generator {
    yield Step::One->value ** $b->n;
    yield ~Step::Two->value;
}
class BoxForGen { public function __construct(public int $n) {} }
var_dump(iterator_to_array(genCombo()));
