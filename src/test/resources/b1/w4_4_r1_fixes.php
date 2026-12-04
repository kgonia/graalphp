<?php
function j($v) { return json_encode($v); }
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
}
class StrObj {
    public string $s;
    public function __construct(string $s) { $this->s = $s; }
    public function __toString(): string { return $this->s; }
    public function __destruct() { echo "~Str:{$this->s}\n"; }
}
class P2A {
    function m() {}
    static function sm() {}
    function __call($n, $a) {}
    static function __callStatic($n, $a) {}
}
class P2B extends P2A {}
class P2Static {
    public static function c($v) { return "P2Static:$v"; }
}

function mutateGlobal() {
    global $gval;
    $gval = 9;
    return 9;
}
function mutateRef(&$v) { $v = 77; return 77; }
function f1() { echo "f1\n"; return 1; }
function f2() { echo "f2\n"; return 2; }
function genLiveMatch(&$box) {
    return match ($box) {
        (yield "wait") => "gen-live",
        default => "gen-copy",
    };
}
function r(&$x, $y = 0) { $x = "set"; return $y; }
function vr(&$a, &...$rest) { $a = "A"; foreach ($rest as &$e) $e = "R"; return count($rest); }
function takeTwo($a, $y = null) { return "ok"; }
function tr(int &...$xs) { $tmp = 1; }
function tr2(int &...$xs) { $xs[1] = 99; $xs[2] = 100; }
function rv(&...$xs) { foreach ($xs as $i => &$v) $v = $v . "!"; }
function vr2($prefix, int &...$xs) { foreach ($xs as &$v) $v += $prefix; }
function tg1(int ...$xs) { return func_get_args(); }
function th(int ...$xs) { throw new Exception("boom"); }
function thr(int &...$xs) { $xs[1] = 99; return func_get_args(); }
function tstr(string ...$xs) { return func_get_args(); }

// =====================================================================
// P1-1: match on CV subject reads live variable on non-jump-table paths
// =====================================================================
function testP1_1() {
    echo "=== P1-1: match live CV ===\n";
    $x = 1;
    echo "live-assign => " . match ($x) { $x = 2 => "live", default => "copy" } . "\n";

    global $gval;
    $gval = 1;
    echo "live-global => " . match ($gval) { mutateGlobal() => "g9", default => "g-other" } . "\n";

    $rv = 1;
    echo "live-ref => " . match ($rv) { mutateRef($rv) => "r77", default => "r-other" } . "\n";

    try {
        echo match ($u1) {
            f1() => "a",
        };
    } catch (UnhandledMatchError $e) {
        echo "u1 => " . $e->getMessage() . " @" . $e->getLine() . "\n";
    }
    try {
        echo match ($u2) {
            f1() => "a",
            f2() => "b",
        };
    } catch (UnhandledMatchError $e) {
        echo "u2 => " . $e->getMessage() . " @" . $e->getLine() . "\n";
    }
    echo "u3-defonly => " . match ($u3) { default => "def" } . "\n";
    try {
        echo match ($u4) {};
    } catch (UnhandledMatchError $e) {
        echo "u4-empty => " . $e->getMessage() . " @" . $e->getLine() . "\n";
    }
    try {
        echo match ($u5) {
            1 => "a",
            2 => "b",
        };
    } catch (UnhandledMatchError $e) {
        echo "u5-jt => " . $e->getMessage() . " @" . $e->getLine() . "\n";
    }
    echo "u6-def-in-cond => " . match ($u6) { ($u6 = 42) => "m42", default => "no" } . "\n";

    $ds = new D("subj");
    echo "live-d17 => " . match ($ds) { new D("c1") => "a", new D("c2") => "b", default => "d" } . "\n";
    unset($ds);

    $gbox = 1;
    $g = genLiveMatch($gbox);
    echo "gen-yield => " . $g->current() . "\n";
    $gbox = 55;
    $g->send(55);
    echo "gen-return => " . $g->getReturn() . "\n";
}

// =====================================================================
// P1-2: call_user_func with named args / unpack -> Forward semantics
// =====================================================================
function testP1_2() {
    echo "=== P1-2: call_user_func Forward semantics ===\n";
    $cx = 1;
    var_dump(call_user_func("r", $cx, y: 7), $cx);
    var_dump(call_user_func("r", x: $cx), $cx);
    var_dump(call_user_func("r", x: 5));
    trap("cuf-unknown-after-byref", fn() => call_user_func("r", 1, zz: 2));
    trap("cuf-invalid-named", fn() => call_user_func("nope", a: 1));
    trap("cuf-invalid-pos", fn() => call_user_func("nope"));
    trap("cuf-dup-callback", fn() => call_user_func("r", callback: "r"));
    var_dump(call_user_func(y: 6, callback: "r", x: 5));
    var_dump(call_user_func("r", $cx, ...[9]), $cx);
    var_dump(call_user_func("r", ...["x" => $cx, "y" => 8]), $cx);
    echo "cuf-builtin-named => " . call_user_func("substr", "hello", length: 2, offset: 1) . "\n";
    $cp = 1; $cq = 2;
    var_dump(call_user_func("vr", $cp, $cq, k: $cx), $cp, $cq, $cx);
    echo "cuf-d17-ok => " . call_user_func("takeTwo", new D("cuf1"), y: new D("cuf2")) . "\n";
    try {
        call_user_func("nope", new D("cuf3"), y: new D("cuf4"));
    } catch (TypeError $e) {
        $msg = $e->getMessage();
        unset($e);
        echo "cuf-d17-badcb => THROW TypeError: $msg\n";
    }
}

// =====================================================================
// P1-3: By-ref variadic tail (int &...$xs and untyped &...$xs)
// =====================================================================
function testP1_3() {
    echo "=== P1-3: by-ref variadic tail ===\n";
    $a = "1"; $b = "2"; $c = "3";
    tr($a, $b, $c);
    var_dump($a, $b, $c);

    $a = "1"; $b = "2"; $c = "3";
    tr2($a, $b, $c);
    var_dump($a, $b, $c);

    $a = "a"; $b = "b"; $c = "c"; $d = "d";
    rv($a, $b, $c, $d);
    var_dump($a, $b, $c, $d);

    $a = "10"; $b = "20"; $c = "30";
    vr2(5, $a, $b, $c);
    var_dump($a, $b, $c);

    $dynTr2 = "tr2";
    $a = "1"; $b = "2"; $c = "3";
    $dynTr2($a, $b, $c);
    var_dump($a, $b, $c);

    $dynRv = "rv";
    $a = "x"; $b = "y"; $c = "z";
    $dynRv($a, $b, $c);
    var_dump($a, $b, $c);

    trap("tr-lit-1", fn() => tr(5));
    trap("tr-lit-2", fn() => tr($a, 5));
}

// =====================================================================
// P2-1: Fake-closure == equality for first-class callables
// =====================================================================
function testP2_1() {
    echo "=== P2-1: fake-closure == ===\n";
    $o1 = new P2A; $o2 = new P2A; $ob = new P2B;
    $strSm = "P2A::sm";
    $arrSm = ["P2B", "sm"];
    echo "fcc-eq => " . j([
        strlen(...) == strlen(...),
        strlen(...) === strlen(...),
        strlen(...) != strlen(...),
        strlen(...) <=> strlen(...),
        strlen(...) == trim(...),
        strlen(...) <=> trim(...),
        $o1->m(...) == $o1->m(...),
        $o1->m(...) == $o2->m(...),
        P2A::sm(...) == P2A::sm(...),
        P2A::sm(...) == P2B::sm(...),
        P2B::sm(...) == P2B::sm(...),
        $o1->sm(...) == P2A::sm(...),
        $ob->sm(...) == P2B::sm(...),
        $strSm(...) == P2A::sm(...),
        $arrSm(...) == P2B::sm(...),
        $o1->foo(...) == $o1->foo(...),
        $o1->foo(...) == $o1->bar(...),
        P2A::foo(...) == P2A::foo(...),
        P2A::foo(...) == P2B::foo(...),
        in_array(strlen(...), [strlen(...)]),
        in_array(strlen(...), [strlen(...)], true),
        (function(){}) == (function(){}),
        strlen(...) == (function(){}),
    ]) . "\n";
}

// =====================================================================
// P2-2: $a?->b::c(...) compiles and short-circuits
// =====================================================================
function testP2_2() {
    echo "=== P2-2: nullsafe static FCC ===\n";
    $fUndef = $undefNs?->b::c(...);
    var_dump($fUndef);
    $nullNs = null;
    $fNull = $nullNs?->b::c(...);
    var_dump($fNull);
    $holder = new stdClass();
    $holder->b = P2Static::class;
    $fOk = $holder?->b::c(...);
    echo "ns-static-fcc => " . $fOk(7) . "\n";
}

// =====================================================================
// P2-3: Typed variadic coercion reflected in func_get_args & getTrace
// =====================================================================
function testP2_3() {
    echo "=== P2-3: typed variadic func_get_args & trace ===\n";
    var_dump(tg1("1"));
    var_dump(tg1("1", "2", "3"));
    var_dump(tg1("1", k: "2"));

    try { th("5"); } catch (Exception $e) { echo $e->getTraceAsString(), "\n"; }
    try { th("5", "6"); } catch (Exception $e) { echo $e->getTraceAsString(), "\n"; }
    try { th("5", k: "6"); } catch (Exception $e) { echo $e->getTraceAsString(), "\n"; }

    $tx1 = "1"; $tx2 = "2";
    var_dump(thr($tx1, $tx2), $tx1, $tx2);

    var_dump(tstr(new StrObj("hi"), new StrObj("lo")));
}

testP1_1();
testP1_2();
testP1_3();
testP2_1();
testP2_2();
testP2_3();
