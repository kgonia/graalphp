<?php
function show($label, $fn) {
    try {
        $r = $fn();
        echo "$label => " . json_encode($r) . " (" . gettype($r) . ")\n";
    } catch (Throwable $e) {
        echo "$label => THROW " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}

class D {
    public function __construct(public string $tag) {}
    public function __destruct() { echo "~{$this->tag}\n"; }
}

$rhsCalls = 0;
function rhs($v) { global $rhsCalls; $rhsCalls++; return $v; }

// Var: undefined (no warning!), null, falsy non-null (0, "", false, [])
$u ??= rhs(10);
$u ??= rhs(20);
$vNull = null;
$r1 = ($vNull ??= rhs(30));
$vZero = 0; $r2 = ($vZero ??= rhs(40));
$vEmpty = ""; $r3 = ($vEmpty ??= rhs("x"));
$vFalse = false; $r4 = ($vFalse ??= rhs(true));
$vArr = []; $r5 = ($vArr ??= rhs([1]));
echo "vars => u=$u r1=$r1 r2=$r2 r3='$r3' r4=" . ($r4 ? 't' : 'f') . " r5=" . json_encode($r5) . " rhsCalls=$rhsCalls\n";

// Prop: normal, dynamic, typed uninit, readonly, magic __isset/__get/__set
class PropBox {
    public $p = null;
    public int $i;
    public readonly ?int $ro;
    public static ?int $sp = null;
    public static int $styped;
    public array $arr = [];
    public function testRo() {
        $a = ($this->ro ??= 7);
        $b = ($this->ro ??= rhs(9));
        return [$a, $b];
    }
    public function testRoNull() {
        $this->ro = null;
        return ($this->ro ??= 5);
    }
}

$pb = new PropBox();
$pb->p ??= rhs("set");
$pb->p ??= rhs("skip");
$dyn = 'p';
$rp1 = ($pb->$dyn ??= rhs("skip2"));
$ri = ($pb->i ??= "42");
$rs1 = (PropBox::$sp ??= 11);
$rs2 = (PropBox::$sp ??= rhs(22));
$rs3 = (PropBox::$styped ??= "33");
echo "props => p={$pb->p} rp1=$rp1 ri=$ri(" . gettype($ri) . ") rs=[$rs1,$rs2,$rs3] rhsCalls=$rhsCalls\n";
show("ro-init-skip", fn() => $pb->testRo());
$pb2 = new PropBox();
show("ro-null-err", fn() => $pb2->testRoNull());

// Magic __isset / __get / __set
class MagicBox {
    public array $data = [];
    public function __isset($k) { echo "M::isset($k)\n"; return isset($this->data[$k]); }
    public function __get($k) { echo "M::get($k)\n"; return $this->data[$k] ?? null; }
    public function __set($k, $v) { echo "M::set($k,$v)\n"; $this->data[$k] = $v; }
}
$mb = new MagicBox();
echo "m1=" . ($mb->x ??= rhs("A")) . "\n";
echo "m2=" . ($mb->x ??= rhs("B")) . "\n";

// ArrayAccess
class AABox implements ArrayAccess {
    public array $d = [];
    public function offsetExists($k): bool { echo "AA::exists($k)\n"; return array_key_exists($k, $this->d); }
    public function offsetGet($k): mixed { echo "AA::get($k)\n"; return $this->d[$k]; }
    public function offsetSet($k, $v): void { echo "AA::set($k,$v)\n"; $this->d[$k] = $v; }
    public function offsetUnset($k): void { unset($this->d[$k]); }
}
$aa = new AABox();
echo "aa1=" . ($aa['k'] ??= rhs("V1")) . "\n";
echo "aa2=" . ($aa['k'] ??= rhs("V2")) . "\n";
$aa->d['n'] = null;
echo "aa3=" . ($aa['n'] ??= rhs("V3")) . "\n";

// Dim chains, prop-dim, globals, single key & receiver evaluation
$keyCount = 0; $objCount = 0;
function keyOnce($k) { global $keyCount; $keyCount++; return $k; }
function objOnce($o) { global $objCount; $objCount++; return $o; }
$nested = [];
$nested[keyOnce('a')][keyOnce('b')] ??= rhs(100);
$nested[keyOnce('a')][keyOnce('b')] ??= rhs(200);
$pb->arr[keyOnce('z')] ??= rhs(300);
objOnce($pb)->p ??= rhs("never");
$GLOBALS['w43_cg'] ??= rhs(400);
$GLOBALS['w43_cg'] ??= rhs(500);
echo "once => nested={$nested['a']['b']} arr={$pb->arr['z']} g={$GLOBALS['w43_cg']} keyCount=$keyCount objCount=$objCount rhsCalls=$rhsCalls\n";

// D17 refcounting
echo "--- D17 coalesce ---\n";
$darr = [];
$darr['k'] ??= new D("c1");
$darr['k'] ??= new D("never-created");
$kept = ($darr['k'] ??= new D("also-never"));
echo "clearing\n";
$darr = [];
$kept = null;
echo "done\n";
