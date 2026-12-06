<?php
// const declarations, constants in default values, print, xor, switch labels and closure statics.
const LIMIT = 3;
const NAMES = ['a', 'b'], JOINED = LIMIT . '-' . 'x';
define('RUNTIME_DEFAULT', 'rd');

function withDefaults($n = LIMIT, $list = NAMES, $label = JOINED, $rt = RUNTIME_DEFAULT, $sum = LIMIT * 2, $e = E_USER_NOTICE) {
    return "$n " . count($list) . " $label $rt $sum $e";
}
echo withDefaults(), "\n";
echo withDefaults(1, []), "\n";

class Config {
    const MAX = LIMIT + 1;
    public $items = NAMES;
    public static $scale = LIMIT * 10;
    public function size($factor = self::MAX * LIMIT) { return $factor; }
}
$cfg = new Config();
echo Config::MAX, ' ', count($cfg->items), ' ', Config::$scale, ' ', $cfg->size(), "\n";

// const redeclared warns like define()
const LIMIT = 4;
echo LIMIT, "\n";

// print is an expression with the value 1
print "printed\n";
$r = print "printed again\n";
var_dump($r);
$flag = false;
$flag or print "or print\n";

// xor evaluates both operands
function side($v) { echo "side($v) "; return $v; }
var_dump(side(true) xor side(false));
var_dump(side(1) xor side('x'));
var_dump(side(0) xor side(null));

// switch case labels may be any expression, compared in order until one matches
const RED = 'red';
class Color { const BLUE = 'blue'; }
function label($c) {
    switch ($c) {
        case RED: return 'constant';
        case Color::BLUE: return 'class constant';
        case strtoupper('green'): return 'call';
        case side('dyn') . 'amic': return 'computed';
        default: return 'default';
    }
}
foreach (['red', 'blue', 'GREEN', 'dynamic', 'other'] as $c) echo label($c), "\n";

// static variables in closures belong to each closure object
function makeCounter() {
    return function () {
        static $n = 0;
        return ++$n;
    };
}
$c1 = makeCounter();
$c2 = makeCounter();
echo $c1(), $c1(), $c1(), ' ', $c2(), $c2(), "\n";
$arrowless = function () { static $calls = []; $calls[] = count($calls); return $calls; };
$arrowless();
var_dump($arrowless());
function plainStatic() { static $s = LIMIT; return $s++; }
echo plainStatic(), plainStatic(), "\n";
