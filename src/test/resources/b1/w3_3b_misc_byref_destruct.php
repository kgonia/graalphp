<?php
// A by-reference result whose old value has a destructor: parse_str() and sscanf() release the old value when they
// assign the result (its destructor runs then, before the call returns), and an old array's objects go with it.
class D {
    public $n;
    function __construct($n) { $this->n = $n; }
    function __destruct() { echo "destruct {$this->n}\n"; }
}
$r = new D("parse_str");
echo "before\n";
parse_str("a=1&b[]=2", $r);
echo "after\n";
var_dump($r);
$x = new D("x");
$y = new D("y");
echo "sscanf: ", sscanf("12 ab", "%d %s", $x, $y), "\n";
echo "after sscanf\n";
var_dump($x, $y);
$z = new D("z");
echo "sscanf2: ", sscanf("12", "%d %s", $x, $z), "\n";
var_dump($x, $z);
$w = new D("w");
echo "sscanf3: ", sscanf("", "%d", $w), "\n";
var_dump($w);
$arr = [new D("in-array"), [new D("nested")]];
parse_str("q=1", $arr);
var_dump($arr);
$kept = new D("kept");
$alias = $kept;
parse_str("k=v", $kept);
echo "alias still: ", $alias->n, "\n";
$alias = null;
function scanInto(&$out) { echo "scan: ", sscanf("7", "%d", $out), "\n"; }
$v = new D("through-function");
scanInto($v);
var_dump($v);
$z = null;
$w = null;
echo "done\n";
