<?php
class Item {
    public function __construct(public $n) {}
    public function __destruct() { echo "drop ", $this->n, "\n"; }
    private function hidden() {}
}
class Locked { private function __construct() {} }
function lifetimes() {
    $r = new ReflectionObject(new Item(1)); echo "held\n"; unset($r);
    $value = new Item(2);
    $c = function ($x) use ($value) { return $value; };
    $f = new ReflectionFunction($c);
    $p = $f->getParameters()[0];
    unset($f, $value, $c);
    echo "parameter ", $p->name, "\n";
    $ret = $p->getDeclaringFunction()->invoke(0); unset($ret, $p);
}
function errors() {
    $r = new ReflectionClass(Item::class);
    $tests = [
        fn() => new ReflectionClass('Absent'),
        fn() => new ReflectionFunction('absent'),
        fn() => $r->getMethod('absent'),
        fn() => $r->getProperty('absent'),
        fn() => new ReflectionClassConstant(Item::class, 'ABSENT'),
        fn() => new ReflectionParameter([Item::class, '__construct'], 'bad'),
        fn() => new ReflectionParameter([Item::class, '__construct'], 2),
        fn() => $r->getMethod('hidden')->invoke(null),
        fn() => (new ReflectionClass(Locked::class))->newInstance(),
    ];
    foreach ($tests as $f) {
        try { $f(); } catch (ReflectionException $e) { echo get_class($e), ' ', $e->getMessage(), "\n"; }
    }
}
lifetimes(); errors();

#[Attribute(Attribute::TARGET_PROPERTY)] class PropertyOnly {}
#[Attribute] class Once {}
#[PropertyOnly, Once, Once, Missing, stdClass] class BadAttributes {}
foreach ((new ReflectionClass(BadAttributes::class))->getAttributes() as $a) {
    try { $a->newInstance(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
}
