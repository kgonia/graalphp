<?php
function j($v) { return json_encode($v); }
function side($tag, $val = 1) { echo "side:$tag\n"; return $val; }
function after() { echo "after\n"; return "!"; }
function trap(string $label, callable $fn) {
    try {
        echo "$label => " . j($fn()) . "\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

class D {
    public string $tag;
    public function __construct(string $tag) { $this->tag = $tag; }
    public function __destruct() { echo "~{$this->tag}\n"; }
    public function m() { echo "m:{$this->tag}\n"; return "M"; }
}
class Stat {
    public const C = 99;
    public static $p = "sp";
    public static function sm($x) { return "sm:$x"; }
}
class Node {
    public $p;
    public $next;
    public $arr;
    public $cls;
    public function __construct($p = null) { $this->p = $p; }
    public function get($k = 0) { echo "get:$k\n"; return $this->next; }
    public function val($x) { return $this->p . ":" . $x; }
}
class Magic {
    public function __isset($name) { echo "__isset:$name\n"; return $name === "yes"; }
    public function __get($name) { echo "__get:$name\n"; return "G:$name"; }
}
function takeRef(&$x) { $x = 1; }

function testChains() {
    // 1. Null receiver short-circuits whole chain without side effects
    $n = null;
    echo "null-prop => " . j($n?->p) . "\n";
    echo "null-dynprop => " . j($n?->{side("dp", "p")}) . "\n";
    echo "null-meth => " . j($n?->get(side("m1"))) . "\n";
    echo "null-dynmeth => " . j($n?->{side("dm", "get")}(side("m2"))) . "\n";
    echo "null-long => " . j($n?->get(side("c1"))->arr[side("c2")]->val(side("c3"))) . "\n";
    echo "null-statcall => " . j($n?->cls::sm(side("sc"))) . "\n";
    echo "null-paren => " . j(($n?->p)->next) . "\n";

    // 2. Non-null chains & multi-nullsafe
    $leaf = new Node("leaf");
    $mid = new Node("mid");
    $mid->next = $leaf;
    $mid->arr = ["k" => $leaf];
    $root = new Node("root");
    $root->next = $mid;
    $root->cls = Stat::class;

    echo "ok-prop => " . j($root?->p) . "\n";
    $pn = "p";
    echo "ok-dynprop => " . j($root?->$pn) . "\n";
    echo "ok-chain => " . j($root?->get(1)->arr["k"]->val("ok")) . "\n";
    echo "ok-statcall => " . j($root?->cls::sm(7)) . "\n";
    echo "multi-hit-null => " . j($root?->next?->next?->next?->val(side("never"))) . "\n";
    echo "multi-ok => " . j($root?->next?->next?->val("yes")) . "\n";

    // 3. Non-chain boundaries
    echo "boundary-add => " . j(($n?->p) + side("add", 5)) . "\n";
    trap("boundary-const", fn() => $n?->cls::C);
    trap("boundary-call", fn() => $n?->arr[0](side("bc")));
    return [$root, $leaf];
}

[$root, $leaf] = testChains();
$n = null;

// 4. Quiet contexts: isset, empty, ??
echo "isset-undef => " . j(isset($undefVar?->get(side("u1"))->p)) . "\n";
echo "isset-null => " . j(isset($n?->p)) . "\n";
echo "isset-ok => " . j([isset($root?->p), isset($leaf?->next)]) . "\n";
echo "isset-nested => " . j([isset($root?->next?->next?->p), isset($root?->next?->next?->next?->p)]) . "\n";
$mg = new Magic();
echo "isset-magic => " . j([isset($mg?->yes), isset($mg?->no)]) . "\n";
echo "empty-undef-prop => " . j(empty($undefVar2?->get(side("u2"))->p)) . "\n";
echo "empty-undef-meth => " . j(empty($undefVar3?->get(side("u3")))) . "\n";
echo "coal-undef-prop => " . j($undefVar4?->get(side("u4"))->p ?? "fb1") . "\n";
echo "coal-undef-meth => " . j($undefVar5?->get(side("u5")) ?? "fb2") . "\n";
echo "coal-null => " . j($n?->p ?? "fb3") . "\n";

// 5. Non-null non-object & Closure->__invoke
$num = 123;
echo "int-prop => " . j($num?->p) . "\n";
trap("int-meth", fn() => $num?->m());
$cl = fn($x) => $x * 3;
echo "closure-invoke => " . j($cl?->__invoke(4)) . "\n";

// 6. D17 destructor timing on temporary receiver
echo "--- D17 nullsafe receiver ---\n";
$s = (new D("ns"))?->m() . after();
echo "s=$s\n";

// 7. Passing nullsafe to by-ref param
trap("byref-nullsafe-prop", fn() => takeRef($root?->p));
trap("byref-nullsafe-meth", fn() => takeRef($root?->get(9)));
trap("byref-nullsafe-null-meth", fn() => takeRef($n?->get(9)));
