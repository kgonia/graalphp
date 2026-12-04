<?php
declare(strict_types=1);

interface Describable {
    public function describe(): string;
}

trait RoTrait {
    public readonly string $tag;
}

abstract readonly class RoBase implements Describable {
    public int $id;
    public function __construct(int $id) {
        $this->id = $id;
    }
}

final readonly class RoChild extends RoBase {
    use RoTrait;
    public function __construct(
        int $id,
        public string $name = 'default',
        string $tag = 'v1',
    ) {
        parent::__construct($id);
        $this->tag = $tag;
    }
    public function describe(): string {
        return "$this->id:$this->name:$this->tag";
    }
}

$rc = new RoChild(7);
echo "ro_child:", $rc->describe(), "\n";

// Implicitly readonly properties cannot be modified
try { $rc->id = 8; } catch (Error $e) { echo "mod_id:", $e->getMessage(), "\n"; }
try { $rc->name = 'x'; } catch (Error $e) { echo "mod_name:", $e->getMessage(), "\n"; }
try { $rc->tag = 'v2'; } catch (Error $e) { echo "mod_tag:", $e->getMessage(), "\n"; }

// Dynamic properties throw Error (NOT Deprecated!)
try { $rc->dyn = 1; } catch (Error $e) { echo "dyn_write:", $e->getMessage(), "\n"; }
$k = 'dyn2';
try { $rc->$k = 2; } catch (Error $e) { echo "dyn_named:", $e->getMessage(), "\n"; }
try { $rc->dyn3[] = 3; } catch (Error $e) { echo "dyn_dim:", $e->getMessage(), "\n"; }
try { $r = &$rc->dyn4; } catch (Error $e) { echo "dyn_ref:", $e->getMessage(), "\n"; }

// Magic __set still intercepts undeclared properties on readonly class
readonly class RoMagic {
    public function __construct(public int $x) {}
    public function __set(string $k, mixed $v): void { echo "ro_magic_set:$k=$v\n"; }
}
$rm = new RoMagic(5);
$rm->other = 99;
try { $rm->x = 6; } catch (Error $e) { echo "ro_magic_declared:", $e->getMessage(), "\n"; }

// Anonymous readonly classes
$anon1 = new readonly class(11) {
    public function __construct(public int $v) {}
};
echo "anon1:", $anon1->v, "\n";
try { $anon1->v = 12; } catch (Error $e) { echo "anon1_mod:", $e->getMessage(), "\n"; }
try { $anon1->extra = 1; } catch (Error $e) { echo "anon1_dyn:", $e->getMessage(), "\n"; }

$anon2 = new readonly class(22) extends RoBase {
    public function describe(): string { return "anon:" . $this->id; }
};
echo "anon2:", $anon2->describe(), "\n";
try { $anon2->extra = 1; } catch (Error $e) { echo "anon2_dyn:", $e->getMessage(), "\n"; }

$anon3 = new readonly class() implements Describable {
    public function describe(): string { return "iface_anon"; }
};
echo "anon3:", $anon3->describe(), "\n";
try { $anon3->extra = 1; } catch (Error $e) { echo "anon3_dyn:", $e->getMessage(), "\n"; }

// serialize / unserialize on readonly class (valid + dynamic property error)
$unser = unserialize(serialize($rc));
echo "ro_ser:", $unser->describe(), "\n";
try {
    unserialize('O:7:"RoChild":4:{s:2:"id";i:1;s:4:"name";s:1:"a";s:3:"tag";s:1:"b";s:3:"dyn";i:9;}');
} catch (Error $e) {
    echo "ro_unser_dyn:", $e->getMessage(), "\n";
}
