<?php
declare(strict_types=1);

function takeByRef(&$v): void {
    if (is_object($v)) {
        $v->viaRef = 55;
        $v = new stdClass();
        $v->viaRef = 999;
    }
}

class Box implements ArrayAccess {
    public array $items = [];
    #[ReturnTypeWillChange] public function offsetExists($k) { return isset($this->items[$k]); }
    #[ReturnTypeWillChange] public function offsetGet($k) { return $this->items[$k]; }
    #[ReturnTypeWillChange] public function offsetSet($k, $v) { $this->items[$k] = $v; }
    #[ReturnTypeWillChange] public function offsetUnset($k) { unset($this->items[$k]); }
}

class Holder {
    public readonly int $x;
    protected readonly int $prot;
    private readonly int $priv;
    public readonly ?int $nullable;
    public readonly array $arr;
    public readonly stdClass $obj;
    public readonly Box $box;
    readonly int $implicitPub;

    public function initAll(): void {
        $this->x = 10;
        $this->prot = 20;
        $this->priv = 30;
        $this->nullable = null;
        $this->arr = [1, 2];
        $this->obj = new stdClass();
        $this->obj->k = 1;
        $this->box = new Box();
        $this->implicitPub = 40;
    }

    public function getProtPriv(): string { return "$this->prot,$this->priv"; }
    public function initX(int $v): void { $this->x = $v; }
    public function modX(mixed $v): void { $this->x = $v; }
    public function unsetX(): void { unset($this->x); }
    public function incX(): void { $this->x++; }
    public function addX(): void { $this->x += 5; }
    public function refX(): void { $r = &$this->x; }
    public function refNullable(): void { $r = &$this->nullable; }
    public function appendArr(): void { $this->arr[] = 3; }
    public function writeArrDim(): void { $this->arr[0] = 9; }
    public function unsetArrDim(): void { unset($this->arr[0]); }
    public function opArrDim(): void { $this->arr[0] += 1; }
    public function incArrDim(): void { $this->arr[0]++; }
}

class SubHolder extends Holder {
    public function initParentProps(): void {
        $this->x = 111;
        $this->prot = 222;
    }
    public function getProt(): int { return $this->prot; }
    public function unsetParentX(): void { unset($this->x); }
    public function modParentX(): void { $this->x = 333; }
}

class Unrelated {
    public static function writeX(Holder $h, mixed $v): void { $h->x = $v; }
    public static function unsetX(Holder $h): void { unset($h->x); }
}

// 1. Read before init, isset, empty
$h = new Holder();
echo "isset_uninit:", isset($h->x) ? '1' : '0', ",", empty($h->x) ? '1' : '0', "\n";
try { $v = $h->x; } catch (Error $e) { echo "read_uninit:", $e->getMessage(), "\n"; }
try { $h->incX(); } catch (Error $e) { echo "inc_uninit:", $e->getMessage(), "\n"; }
try { $h->addX(); } catch (Error $e) { echo "add_uninit:", $e->getMessage(), "\n"; }
try { $h->opArrDim(); } catch (Error $e) { echo "op_arr_uninit:", $e->getMessage(), "\n"; }
try { $h->appendArr(); } catch (Error $e) { echo "append_uninit:", $e->getMessage(), "\n"; }
$h->unsetArrDim(); // no-op on uninit readonly array
echo "unset_arr_uninit:ok\n";
try { $h->refX(); } catch (Error $e) { echo "ref_uninit:", $e->getMessage(), "\n"; }
try { $h->refNullable(); } catch (Error $e) { echo "ref_uninit_null:", $e->getMessage(), "\n"; }

// 2. Scope errors before init (write and unset, global and unrelated, precedence over TypeError)
try { $h->x = 1; } catch (Error $e) { echo "init_global:", $e->getMessage(), "\n"; }
try { $h->x = "bad"; } catch (Error $e) { echo "init_global_type:", $e->getMessage(), "\n"; }
try { Unrelated::writeX($h, 1); } catch (Error $e) { echo "init_unrel:", $e->getMessage(), "\n"; }
try { unset($h->x); } catch (Error $e) { echo "unset_uninit_global:", $e->getMessage(), "\n"; }
try { Unrelated::unsetX($h); } catch (Error $e) { echo "unset_uninit_unrel:", $e->getMessage(), "\n"; }

// 3. Unset before init from owner & subclass, then init
$h->unsetX();
$h->unsetX();
$h->initX(5);
echo "after_unset_init:", $h->x, "\n";

$s = new SubHolder();
$s->unsetParentX();
$s->initParentProps();
echo "sub_init:", $s->x, ",", $s->getProt(), "\n";
try { $s->modParentX(); } catch (Error $e) { echo "sub_mod:", $e->getMessage(), "\n"; }

// 4. Init all, modify errors, unset errors, indirect errors
$h2 = new Holder();
$h2->initAll();
echo "initAll:", $h2->x, ",", $h2->getProtPriv(), ",", $h2->implicitPub, ",", isset($h2->x) ? '1' : '0', ",", isset($h2->nullable) ? '1' : '0', "\n";
try { $h2->modX(20); } catch (Error $e) { echo "mod_owner:", $e->getMessage(), "\n"; }
try { $h2->modX("bad"); } catch (Error $e) { echo "mod_type_prec:", $e->getMessage(), "\n"; }
try { $h2->x = 20; } catch (Error $e) { echo "mod_global:", $e->getMessage(), "\n"; }
try { Unrelated::writeX($h2, 20); } catch (Error $e) { echo "mod_unrel:", $e->getMessage(), "\n"; }
try { $h2->unsetX(); } catch (Error $e) { echo "unset_init_owner:", $e->getMessage(), "\n"; }
try { unset($h2->x); } catch (Error $e) { echo "unset_init_global:", $e->getMessage(), "\n"; }
try { $h2->incX(); } catch (Error $e) { echo "inc_init:", $e->getMessage(), "\n"; }
try { $h2->addX(); } catch (Error $e) { echo "add_init:", $e->getMessage(), "\n"; }
try { $h2->refX(); } catch (Error $e) { echo "ref_init:", $e->getMessage(), "\n"; }
try { takeByRef($h2->x); } catch (Error $e) { echo "pass_ref_scalar:", $e->getMessage(), "\n"; }
try { $a = [&$h2->x]; } catch (Error $e) { echo "arr_ref_scalar:", $e->getMessage(), "\n"; }
try { $h2->appendArr(); } catch (Error $e) { echo "arr_append:", $e->getMessage(), "\n"; }
try { $h2->writeArrDim(); } catch (Error $e) { echo "arr_dim_write:", $e->getMessage(), "\n"; }
try { $h2->unsetArrDim(); } catch (Error $e) { echo "arr_dim_unset:", $e->getMessage(), "\n"; }
try { $h2->opArrDim(); } catch (Error $e) { echo "arr_dim_op:", $e->getMessage(), "\n"; }
try { $h2->incArrDim(); } catch (Error $e) { echo "arr_dim_inc:", $e->getMessage(), "\n"; }
try { foreach ($h2 as $k => &$v) {} } catch (Error $e) { echo "foreach_ref:", $e->getMessage(), "\n"; }

// 5. Readonly property holding an object: subprop, ArrayAccess, pass-by-ref temp copy
$h2->obj->k = 42;
$h2->box['a'] = 'hello';
echo "obj_mut:", $h2->obj->k, ",", $h2->box['a'], "\n";
unset($h2->box['a']);
echo "box_unset:", isset($h2->box['a']) ? '1' : '0', "\n";
takeByRef($h2->obj);
echo "obj_after_byref:", $h2->obj->viaRef, "\n";
$roRefObj = &$h2->obj;
$roRefObj = new stdClass();
$roRefObj->k = 777;
echo "obj_untouched:", $h2->obj->k, "\n";
