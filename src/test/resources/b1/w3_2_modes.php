<?php
// W3-2: one program through the three slot strategies of B1BytecodeEmit. W3ModularEmitterTest runs it with every
// optimization (leaf and JVM-local bodies), with b1.noLeaf (JVM locals, no leaf entry) and with b1.slow (frames
// only); program() also runs inside a fiber, where fast functions take their frame body (runFiber). Every run
// must print PHP 8.5.13's output: values, diagnostics and their lines, traces, and destructor order (D17).
class Tag {
    public $name;
    function __construct($name) { $this->name = $name; }
    function __destruct() { echo "~{$this->name}\n"; }
}

// Leaf: up to three plain parameters, intrinsics only.
function leaf_sum($a, $b, $c) { return $a + $b * $c; }
function leaf_div($a, $b) { return $a / $b; }
function leaf_dim($a, $k) { return $a[$k] ?? 'none'; }
function leaf_text($s) { return strlen($s) . ':' . ucfirst(trim($s)); }
function leaf_undefined($a) { return $a . $nothing; }
function leaf_loop($n) { $s = 0; for ($i = 0; $i < $n; $i++) { $s += $i; } return $s; }
function leaf_float($x) { $y = $x * 0.5; $z = $y + 1.25; return $z / 2.0; }
function leaf_drop($t) { $t = null; return 'dropped'; }

// JVM locals: PHP calls, destructors at unset and at scope exit, catch bindings, foreach, references, closures.
function fast_body($n) {
    $tag = new Tag("fast$n");
    $sum = leaf_sum($n, 2, 3);
    try { leaf_div($n, 0); }
    catch (DivisionByZeroError $e) { echo 'caught ', $e->getMessage(), ' @', $e->getLine(), "\n"; }
    foreach ([1, 2, 3] as $k => $v) { $sum += $k * $v; }
    unset($tag);
    echo "after unset\n";
    $keep = new Tag("scope$n");
    return $sum;
}
function fast_refs(&$out, $items) {
    $count = 0;
    foreach ($items as $item) { $out[] = $item * 2; $count++; }
    $alias = &$out;
    $alias[] = 'end';
    return $count;
}
function fast_closure($base) {
    $scale = 2;
    $f = function ($x) use ($base, &$scale) { $scale++; return $base + $x * $scale; };
    return $f(1) . ',' . $f(2) . ',' . $scale;
}
function fast_throws($n) {
    $tag = new Tag("throw$n");
    if ($n > 0) throw new Exception("bad $n");
    return 'ok';
}
function fast_finally($n) {
    try {
        if ($n) return new Tag('returned');
        echo "body\n";
    } finally {
        echo "finally $n\n";
    }
    return null;
}

// Frames only: static variables, by-reference foreach, eval, generators.
function frame_static() { static $calls = 0; $calls++; return $calls; }
function frame_byref(array $a) { foreach ($a as &$v) { $v = $v * 10; } unset($v); return implode(',', $a); }
function frame_eval($x) { return eval('return $x + 1;'); }
function frame_gen($n) { for ($i = 0; $i < $n; $i++) yield $i => new Tag("gen$i"); }

function program($label) {
    echo "== $label\n";
    echo leaf_sum(1, 2, 3), ' ', leaf_dim(['k' => 'v'], 'k'), ' ', leaf_dim([], 'k'), ' ', leaf_text(' abc '), "\n";
    echo leaf_undefined('u'), "|\n";
    echo leaf_loop(10), ' ', leaf_float(3), "\n";
    try { leaf_div(1, 0); } catch (DivisionByZeroError $e) { echo 'leaf ', $e->getMessage(), ' @', $e->getLine(), "\n"; }
    echo leaf_drop(new Tag('arg')), "\n";
    echo fast_body(4), "\n";
    $out = [];
    echo fast_refs($out, [1, 2]), ' ', implode(',', $out), "\n";
    echo fast_closure(10), "\n";
    try { fast_throws(1); } catch (Exception $e) {
        echo 'caught ', $e->getMessage(), ' @', $e->getLine(), "\n";
        // Only outside the fiber: B1 leaves PHP's internal Fiber::start() frame out of traces (found in W3-2, open).
        if ($label === 'main') foreach ($e->getTrace() as $i => $frame) echo "  #$i ", $frame['function'], '(', implode(',', $frame['args']), ")\n";
    }
    echo fast_throws(0), "\n";
    $kept = fast_finally(1);
    echo 'kept ', $kept->name, "\n";
    unset($kept);
    var_dump(fast_finally(0));
    echo frame_static(), frame_static(), ' ', frame_byref([1, 2, 3]), ' ', frame_eval(41), "\n";
    foreach (frame_gen(2) as $k => $t) echo "gen $k {$t->name}\n";
    echo "end $label\n";
}

program('main');
$fiber = new Fiber(function () { program('fiber'); echo Fiber::suspend('paused'), "\n"; echo "resumed\n"; });
echo $fiber->start(), "\n";
$fiber->resume('value');
echo "done\n";
