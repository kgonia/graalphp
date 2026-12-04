<?php
declare(strict_types=1);

class D {
    public function __construct(public string $tag) {}
    public function __destruct() { echo "dtor:$this->tag\n"; }
}

// 1. Magic __get / __set / __unset interaction
class MagicRo {
    public readonly int $x;
    public function __get(string $k): mixed { echo "magic_get:$k\n"; return 999; }
    public function __set(string $k, mixed $v): void { echo "magic_set:$k=$v\n"; }
    public function __unset(string $k): void { echo "magic_unset:$k\n"; }
    public function test(): void {
        try { $v = $this->x; } catch (Error $e) { echo "m_read_uninit:", $e->getMessage(), "\n"; }
        unset($this->x); // marks unset, no __unset
        echo "m_after_unset_get:", $this->x, "\n";
        unset($this->x); // calls __unset
        $this->x = 123; // calls __set because unset
    }
}
(new MagicRo())->test();

// 2. clone & __clone reinitialization + D17 destructor timing
class CloneableRo {
    public readonly int $x;
    public readonly D $d;
    public readonly int $uninit;
    public function __construct(int $x, string $tag) {
        $this->x = $x;
        $this->d = new D($tag);
    }
    public function __clone() {
        try { $this->x = "bad"; } catch (TypeError $e) { echo "clone_te:ok\n"; }
        $this->x += 5;
        $this->d = new D('cloned');
        try { $this->x = 999; } catch (Error $e) { echo "clone_twice:", $e->getMessage(), "\n"; }
    }
    public function initUninit(int $v): void { $this->uninit = $v; }
    public function modAfter(): void { $this->x = 0; }
}
$orig = new CloneableRo(10, 'orig');
$copy = clone $orig;
echo "clone_vals:", $orig->x, ",", $copy->x, ",", $orig->d->tag, ",", $copy->d->tag, "\n";
$copy->initUninit(55);
echo "clone_uninit:", $copy->uninit, "\n";
try { $copy->modAfter(); } catch (Error $e) { echo "clone_after:", $e->getMessage(), "\n"; }
unset($orig);
echo "after_orig\n";
unset($copy);
echo "after_copy\n";

class CloneUnset {
    public readonly int $x;
    public function __construct(int $x) { $this->x = $x; }
    public function __clone() {
        unset($this->x);
        $this->x = 77;
        try { $this->x = 88; } catch (Error $e) { echo "clone_unset_twice:", $e->getMessage(), "\n"; }
    }
}
$cu = clone (new CloneUnset(1));
echo "clone_unset_val:", $cu->x, "\n";

// 3. D17 destructor timing on failed write, scope error, array of destructibles, and cycle collection
class D17Ro {
    public readonly D $d;
    public readonly array $items;
    public readonly object $cycle;
    public function setD(D $d): void { $this->d = $d; }
    public function setItems(array $items): void { $this->items = $items; }
    public function setCycle(object $o): void { $this->cycle = $o; }
}
$d17 = new D17Ro();
try {
    $d17->d = new D('scope_rejected');
} catch (Error $e) {
    echo "caught_scope:", $e->getMessage(), "\n";
}
$d17->setD(new D('kept'));
$d17->setItems([new D('arr_item')]);
try {
    $d17->setD(new D('mod_rejected'));
} catch (Error $e) {
    echo "caught_mod:", $e->getMessage(), "\n";
}
unset($d17);
echo "after_d17\n";

// Cycle through readonly property
$c1 = new D17Ro();
$c1->setD(new D('cyc_d'));
$c1->setCycle($c1);
unset($c1);
gc_collect_cycles();
echo "after_gc\n";

// 4. serialize / unserialize with readonly property
class SerRo {
    public function __construct(public readonly int $v) {}
}
$ser = unserialize(serialize(new SerRo(42)));
echo "ser_ro:", $ser->v, "\n";
try { $ser->v = 99; } catch (Error $e) { echo "ser_ro_mod:", $e->getMessage(), "\n"; }

// 5. var_dump of initialized & uninitialized readonly properties
class DumpRo {
    public readonly int $a;
    public readonly int $b;
    public function __construct() { $this->a = 1; }
}
var_dump(new DumpRo());
