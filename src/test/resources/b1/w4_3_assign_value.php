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

class Holder {
    public $p;
    public int $i;
    public float $f;
    public readonly int $ro;
    public static int $si = 0;
    public array $arr = [];
    public function __set($k, $v) { echo "__set($k)\n"; }
    public function setRo($v) { return ($this->ro = $v); }
}

class AA implements ArrayAccess {
    public array $d = [];
    public function offsetExists($k): bool { return isset($this->d[$k]); }
    public function offsetGet($k): mixed { return $this->d[$k] ?? null; }
    public function offsetSet($k, $v): void { $this->d[$k] = "wrapped:$v"; }
    public function offsetUnset($k): void { unset($this->d[$k]); }
}

$h1 = new Holder();
$h2 = new Holder();
show("prop-basic", fn() => $x = $h1->p = "val");
show("prop-chain", fn() => [$a = $h1->p = $h2->p = 42, $h1->p, $h2->p]);
show("prop-if", fn() => ($h1->p = "yes") !== null);
$dyn = 'p';
show("prop-dyn", fn() => $r = $h1->$dyn = "dynval");
show("prop-int-coerce", fn() => $h1->i = "42");
show("prop-float-coerce", fn() => $h1->f = 5);
show("prop-magic-set", fn() => $h1->ghost = "hello");
show("prop-ro-init", fn() => $h1->setRo("77"));
show("prop-ro-mod", fn() => $h1->setRo(88));
show("static-prop-coerce", fn() => Holder::$si = "99");

// Dim assignments as expression value
$arr = [];
show("dim-key", fn() => $r = $arr['k'] = 10);
show("dim-append", fn() => $r = $arr[] = 20);
show("dim-nested", fn() => $r = $arr['n']['m'] = 30);
show("dim-prop-arr", fn() => $r = $h1->arr['x'] = 40);
show("dim-globals", fn() => [$r = $GLOBALS['w43_g'] = 55, $GLOBALS['w43_g']]);
$aa = new AA();
show("dim-aa", fn() => [$r = $aa['k'] = "raw", $aa['k']]);
$s = "xyz";
show("dim-str-offset", fn() => [$r = $s[0] = "abc", $s]);
show("dim-str-neg-oob", fn() => $s[-10] = "xy");

// Evaluation order
$log = [];
function getObj(&$log, $o) { $log[] = 'obj'; return $o; }
function getKey(&$log) { $log[] = 'key'; return 'ek'; }
function getVal(&$log) { $log[] = 'val'; return 'ev'; }
$rOrder1 = (getObj($log, $h1)->p = getVal($log));
$rOrder2 = ($arr[getKey($log)] = getVal($log));
echo "eval-order => " . implode(',', $log) . " [$rOrder1,$rOrder2]\n";

// D17 refcounting
echo "--- D17 assign prop ---\n";
$owner = new Holder();
$keep = ($owner->p = new D("p1"));
echo "clear prop\n";
$owner->p = null;
echo "clear keep\n";
$keep = null;

echo "--- D17 assign dim in call ---\n";
function take($a, $b) { echo "in-take\n"; }
$bag = [];
take($bag['d'] = new D("d1"), $bag['d'] = null);
echo "after-take\n";
