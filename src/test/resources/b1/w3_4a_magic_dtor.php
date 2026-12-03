<?php
// P0-4: D17 destructor timing for __get and ArrayAccess::offsetGet temporaries
class D {
    public $tag;
    public $n = 0;
    function __construct($t) { $this->tag = $t; echo "+$t "; }
    function __destruct() {
        echo "-{$this->tag} ";
        if ($this->tag === "boom") throw new Exception("dtor!");
    }
    function __toString() { return "S({$this->tag})"; }
    function ping() { echo "ping({$this->tag}) "; return 42; }
}
class M {
    function __get($n) { return new D($n); }
}
class AA implements ArrayAccess {
    function offsetExists($k): bool { return true; }
    function offsetGet($k): mixed { return new D("aa:$k"); }
    function offsetSet($k, $v): void {}
    function offsetUnset($k): void {}
}
function sink($x) { echo "sink({$x->tag}) "; }
function sink2($x) { echo "s1 "; unset($x); echo "s2 "; }
function ret($m) { return $m->r; }
function runInFrame() {
    $m = new M;
    $a = new AA;
    echo "[1] "; $m->a; echo "after1\n";
    echo "[2] "; $m->b->n = 1; echo "after2\n";
    echo "[3] "; $m->c->ping(); echo "after3\n";
    echo "[4] "; sink($m->d); echo "after4\n";
    echo "[4b] "; sink2($m->d2); echo "after4b\n";
    echo "[5] "; $x = $m->e; echo "after5 "; unset($x); echo "done5\n";
    echo "[6] "; echo $m->f, " "; echo "after6\n";
    echo "[7] "; $y = ret($m); echo "after7 "; unset($y); echo "done7\n";
    echo "[8] "; if ($m->g) { echo "then "; } echo "after8\n";
    echo "[9] "; $z = ($m->h === $m->i); echo "after9\n";
    echo "[10] "; $a["k1"]; echo "after10\n";
    echo "[11] "; $a["k2"]->n = 1; echo "after11\n";
    echo "[12] ";
    try {
        $m->boom;
        echo "NOT-REACHED\n";
    } catch (Exception $e) {
        echo "caught:", $e->getMessage(), " ";
    }
    echo "after12\n";
}
runInFrame();
echo "end\n";
