<?php

// Exponentiation: right-associative, unary minus precedence, int->float promotion, negative exp
var_dump(2 ** 3 ** 2);
var_dump((2 ** 3) ** 2);
var_dump(-2 ** 2);
var_dump((-2) ** 2);
var_dump(2 ** 0, 0 ** 0, 1 ** 100, (-1) ** 3, (-1) ** 4);
var_dump(2 ** -2, 2 ** 62, 2 ** 63, (-2) ** 63, (-2) ** 64);
var_dump(0 ** -1);
var_dump(2.5 ** 2, '3' ** '2', true ** 5, false ** 0, null ** 2);

// Compound **= on var, dim, property, static property
class PowBox {
    public int|float $p = 3;
    public static int|float $s = 2;
}
$x = 2;
$x **= 5;
$a = ['k' => 4];
$a['k'] **= 3;
$box = new PowBox();
$box->p **= 3;
PowBox::$s **= 4;
var_dump($x, $a['k'], $box->p, PowBox::$s);

// Const expression ** and ~
const POW_C = 2 ** 10;
const BITNOT_C = ~5;
const BITNOT_STR = ~'A';
var_dump(POW_C, BITNOT_C, bin2hex(BITNOT_STR));

// Bitwise NOT ~
var_dump(~0, ~-1, ~42, ~PHP_INT_MIN, ~PHP_INT_MAX);
var_dump(~3.0, ~3.7, ~-3.7, ~1e20, ~NAN, ~INF);
var_dump(bin2hex(~'abc'), bin2hex(~''), ~~'Hello, PHP!');

// TypeError on unsupported types for ~
foreach ([true, false, null, [1], new stdClass()] as $i => $v) {
    try {
        ~$v;
        echo "bitnot $i: ok\n";
    } catch (Throwable $e) {
        echo "bitnot $i: " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}
