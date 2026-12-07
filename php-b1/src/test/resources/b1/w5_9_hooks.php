<?php
// PHP 8.4 property hooks: backed and virtual, short and block bodies, typed and implicit $value, parent hooks,
// final hooks, isset/unset, magic methods, private shadowing and Reflection.

class Temperature {
    public float $celsius = 0.0 {
        set(float|int $value) {
            if ($value < -273.15) throw new ValueError("below absolute zero");
            $this->celsius = $value;
        }
    }
    public float $fahrenheit {
        get => $this->celsius * 9 / 5 + 32;
        set => $this->celsius = ($value - 32) * 5 / 9;
    }
    public string $label {
        get => __PROPERTY__ . '=' . $this->celsius;
    }
}

$t = new Temperature();
$t->celsius = 100;
var_dump($t->celsius, $t->fahrenheit, $t->label);
$t->fahrenheit = 32;
var_dump($t->celsius);
try { $t->celsius = -300; } catch (ValueError $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { $t->label = 'x'; } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(isset($t->fahrenheit), isset($t->label));
try { unset($t->fahrenheit); } catch (Error $e) { echo $e->getMessage(), "\n"; }

// parent::$prop::get()/set(): the parent's hook, or the plain parent property
class Plain { public $name = 'plain'; public int $count = 0; }
class Hooked extends Plain {
    public $name { get => strtoupper(parent::$name::get()); }
    public int $count {
        set {
            echo "set ", var_export(parent::$count::set($value * 2), true), "\n";
        }
    }
}
$h = new Hooked();
var_dump($h->name);
$h->count = 21;
var_dump($h->count);

class Base {
    public string $id = 'base' {
        get { echo __METHOD__, "\n"; return $this->id; }
        final set { echo __METHOD__, "\n"; $this->id = $value; }
    }
}
class Child extends Base {
    #[\Override]
    public string $id {
        get { echo __METHOD__, "\n"; return '<' . parent::$id::get() . '>'; }
    }
}
$c = new Child();
$c->id = 'child';
var_dump($c->id);

// private properties keep their own hooks
class A {
    private $secret { get { return __CLASS__ . ' hook'; } }
    public function read() { return $this->secret; }
}
class B extends A {
    public $secret { get { return __CLASS__ . ' hook'; } }
}
$b = new B();
var_dump($b->read(), $b->secret);

// hooks take precedence over __get / __set
class Magic {
    public $prop {
        get { return 'hooked'; }
        set { echo "set hook: $value\n"; }
    }
    public function __get($n) { return "__get($n)"; }
    public function __set($n, $v) { echo "__set($n)\n"; }
}
$m = new Magic();
var_dump($m->prop);
$m->prop = 1;
$m->other = 2;

foreach (['celsius', 'fahrenheit', 'label'] as $p) {
    $r = new ReflectionProperty(Temperature::class, $p);
    echo $p, ': hooks=', var_export($r->hasHooks(), true), ' virtual=', var_export($r->isVirtual(), true),
        ' kinds=', implode(',', array_keys($r->getHooks())), "\n";
}
$r = new ReflectionProperty(Base::class, 'id');
var_dump($r->isFinal(), $r->isAbstract());
