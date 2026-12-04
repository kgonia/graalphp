<?php

class Bag {
    public $p = 1;
    public int $typed = 2;
    public static $sp = 3;

    public function selfRefTest(): void {
        $cb = [&$this, 'selfRefTest'];
        $alias = &$this;
        var_dump($cb[0] === $this, $alias === $this);
        $cb[0] = 'replaced';
        $alias = 'changed';
        var_dump($cb[0], $alias, $this->p);
    }
}

function retVal(): int { return 99; }
function retArr(): array { return [10, 20]; }
function retObj(): Bag { return new Bag(); }

// $o->p = &$x and $o->$k = &$x
$x = 10;
$b = new Bag();
$b->p = &$x;
$b->p = 20;
var_dump($x, $b->p);

$k = 'typed';
$t = 5;
$b->$k = &$t;
$t = 6;
var_dump($b->typed);

// Dynamic property ref
$dyn = 'hello';
$b->extra = &$dyn;
$dyn = 'world';
var_dump($b->extra);

// $a[$k] = &$x and nested dim
$arr = ['a' => 0, 'nested' => [0]];
$v = 42;
$arr['a'] = &$v;
$arr['nested'][0] = &$v;
$v = 43;
var_dump($arr['a']);
var_dump($arr['nested'][0]);

// Static property ref (fixed and dynamic)
$sv = 77;
Bag::$sp = &$sv;
$sv = 78;
var_dump(Bag::$sp);

$cls = Bag::class;
$pname = 'sp';
$sv2 = 88;
$cls::$$pname = &$sv2;
$sv2 = 89;
var_dump(Bag::$sp, $sv);

// Assign ref from a non-variable value (Notice + writes through existing ref!)
$orig = 1;
$alias = &$orig;
$alias = &retVal();
var_dump($orig, $alias);

// Expression form of assign-by-ref
function take(int $n): int { return $n * 2; }
$e1 = 7;
$res = take($e2 = &$e1);
$e2 = 8;
var_dump($res, $e1, $e2);

$b2 = new Bag();
$r = ($b2->p = &$e1);
$e1 = 9;
var_dump($r, $b2->p);

// AST_ARRAY_ELEM by reference: vars, props, dynamic props, dims, temp array/obj
function testArrayElemRefs(): void {
    $ax = 100;
    $bo = new Bag();
    $bo->p = 200;
    $pk = 'p';
    $src = [300];
    $list1 = [&$ax, &$bo->p];
    $list1b = [&$bo->$pk];
    $list1c = [&$src[0]];
    $list2a = [&retArr()[0]];
    $list2b = [&retObj()->p];
    $list1[0] = 101;
    $list1[1] = 201;
    $list1c[0] = 301;
    var_dump($ax, $bo->p);
    var_dump($list1b[0]);
    var_dump($src[0]);
    var_dump($list2a[0]);
    var_dump($list2b[0]);
}
testArrayElemRefs();
(new Bag())->selfRefTest();
