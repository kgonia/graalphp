<?php
// Stage W4-5-Laravel round 1: P0-1, P0-2 and P1-1..P1-8 regressions (PHP 8.5.13 oracle).
class Scoped {
    private function hidden() { return 'hidden'; }
    public function dyn() { $m = 'hidden'; return $this->$m(); }
    public function viaCallback() { return call_user_func([$this, 'hidden']); }
}
class ReadOnce { public readonly int $v; public function __construct() { $this->v = 1; } }
function p0_scope_after_builtin_fcc() {
    echo "-- P0-1\n";
    $f = strlen(...);
    var_dump($f('abc'), (new Scoped)->dyn());
    $up = array_map(strtoupper(...), ['a', 'b']);
    $ro = new ReadOnce;
    $sc = new Scoped;
    var_dump($up, $ro->v, $sc->viaCallback());
    $bound = Closure::bind(function () { return isset($this) ? 'this' : 'none'; }, null, null);
    var_dump($bound());
}
class Doubler { public int $n = 1 { set { $this->n = $value * 2; } } }
class Shouter { public string $s = '' { set => strtoupper($value); } }
class Tripler { public $t = 0 { set => $value * 3; } }
function p0_set_hooks() {
    echo "-- P0-2\n";
    $d = new Doubler; $d->n = 5;
    $s = new Shouter; $s->s = 'hey';
    $t = new Tripler; $t->t = 4;
    var_dump($d->n, $s->s, $t->t);
}
function data() { return ['fromCall' => 2]; }
class Gather { public function gather() { return ['g' => 3]; } public function run() { extract($this->gather()); return $g; } }
function p1_extract() {
    echo "-- P1-1\n";
    var_dump(extract(['a' => 1]), $a);
    var_dump(extract(data()), $fromCall);
    $gather = new Gather;
    var_dump(extract(array_merge(['m' => 4], ['n' => 5])), $m + $n, $gather->run());
    $src = ['r' => 1];
    extract($src, EXTR_REFS);
    $r = 9;
    var_dump($src['r']);
}
function p1_dynamic_frame_builtins() {
    echo "-- P1-2\n";
    $a = 1;
    foreach (['compact', 'extract', 'func_num_args', 'func_get_args', 'get_defined_vars'] as $name) {
        try { $name('a'); echo "no error\n"; } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    }
    try { call_user_func('func_get_arg', 0); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    $names = ['a'];
    var_dump(call_user_func_array('compact', ['a']), call_user_func_array('compact', $names), call_user_func('compact', 'a'));
    try { array_map('get_defined_vars', [1]); } catch (Error $e) { echo $e->getMessage(), "\n"; }
}
class Hooked {
    public string $name { set => strtoupper($value); }
    public string $full { get => $this->first . ' ' . $this->last; }
    public $first = 'a', $last = 'b';
    public array $attrs = [] { get { echo "get attrs\n"; return $this->attrs; } set { $this->attrs = $value; } }
    public int $counter = 0 { get => $this->counter; set(int $v) { $this->counter = $v * 2; } }
    public $virtSet { set { $this->first = $value; } }
}
class HookBase { public int $v = 1 { set { echo "base set\n"; $this->v = $value; } } }
class HookChild extends HookBase { public int $v = 5; }
class HookParent { public $p = 1 { get => $this->p * 10; } }
class HookKid extends HookParent { public $p = 2 { get => parent::$p::get() + 1; } }
function p1_hooks() {
    echo "-- P1-3\n";
    $h = new Hooked;
    $h->name = 'bob';
    $h->counter = 5; $h->counter++; $h->counter += 3;
    var_dump($h->name, $h->full, $h->counter);
    try { $h->attrs['k'] = 2; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { $r = &$h->name; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { unset($h->name); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { var_dump(isset($h->virtSet)); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    var_dump($h);
    var_dump(array_keys(get_object_vars($h)), array_keys((array) $h));
    foreach ($h as $k => $v) echo $k, ' => ', json_encode($v), "\n";
    echo json_encode($h), "\n";
    $c = new HookChild; $c->v = 7;
    $kid = new HookKid;
    $hooks = (new ReflectionProperty('Hooked', 'attrs'))->getHooks();
    var_dump($c->v, $kid->p, array_keys($hooks), $hooks['get']->getName());
}
class Asym {
    public private(set) int $x = 1;
    public protected(set) array $list = [];
    public function bump() { $this->x++; $this->list[] = $this->x; return $this; }
}
function p1_asymmetric() {
    echo "-- P1-4\n";
    $a = new Asym;
    try { $a->x++; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { $a->x += 2; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { $a->list[] = 1; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { $a->list['k'] = 1; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { array_push($a->list, 5); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { $ref = &$a->x; $ref = 100; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    $bumped = $a->bump();
    var_dump($bumped->x);
    var_dump($a->list);
    $px = new ReflectionProperty('Asym', 'x');
    $pl = new ReflectionProperty('Asym', 'list');
    var_dump($px->isPrivateSet(), $px->isProtectedSet(), $pl->isPrivateSet(), $pl->isProtectedSet());
}
#[\Deprecated]
function oldFn() { return 1; }
#[\Deprecated('use newFn', since: '1.0')]
function oldFn2() { return 2; }
class WithDeprecations {
    #[\Deprecated]
    public const X = 'x';
    #[\Deprecated(message: 'm')]
    public function m() { return 'm'; }
}
#[\NoDiscard]
function mustUse() { return 3; }
#[\NoDiscard('because')]
function mustUse2() { return 4; }
function p1_attributes() {
    echo "-- P1-5\n";
    $wd = new WithDeprecations;
    var_dump(oldFn(), oldFn2(), WithDeprecations::X, $wd->m());
    mustUse();
    mustUse2();
    (void) mustUse();
    $kept = mustUse();
    var_dump($kept);
}
function &refgen() { static $a = [1, 2]; return $a; }
function p1_foreach_ref_call() {
    echo "-- P1-6\n";
    foreach (refgen() as &$q) $q++;
    unset($q);
    var_dump(refgen());
}
class AssertProbe { public function check() { try { assert($this instanceof stdClass); } catch (AssertionError $e) { echo $e->getMessage(), "\n"; } } }
function p1_assert() {
    echo "-- P1-7\n";
    $a = 0;
    try { assert(1 === 2); } catch (AssertionError $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { assert($a > 0 && strlen('x') == 1); } catch (AssertionError $e) { echo $e->getMessage(), "\n"; }
    try { assert(\strlen('ab') == 3 && !\is_int(1)); } catch (AssertionError $e) { echo $e->getMessage(), "\n"; }
    try { assert(false, 'custom'); } catch (AssertionError $e) { echo $e->getMessage(), "\n"; }
    (new AssertProbe)->check();
}
class Ctx { private $secret = 's'; }
class M { public function hi() { return 'hi ' . get_class($this); } }
class Svc {}
function p1_closures() {
    echo "-- P1-8\n";
    $peek = function ($x = '') { return $this->secret . $x; };
    var_dump($peek->call(new Ctx, 1), call_user_func([$peek, 'call'], new Ctx, 2));
    $counter = function () { static $n = 0; return ++$n; };
    var_dump($counter->call(new Ctx), $counter->call(new Ctx));
    $st = static function () { return 1; };
    var_dump($st->bindTo(new Ctx), $st->call(new Ctx));
    $unbound = function () { return isset($this) ? get_class($this) : 'none'; };
    $b = $unbound->bindTo(new Ctx);
    var_dump($b(), $b->bindTo(null));
    $fc = strlen(...);
    var_dump($fc->bindTo(null, Ctx::class));
    $mc = Closure::fromCallable([new M, 'hi']);
    var_dump($mc->bindTo(new Ctx), $mc->bindTo(null), $mc->bindTo(new M)());
    var_dump(Closure::bind(function () {}, null, 'stdClass'));
    $plain = function () { return get_class($this); };
    var_dump([$plain, 'bindTo'](new M)(), call_user_func([$plain, 'bindTo'], new M)(),
        call_user_func_array([$plain, 'bindTo'], [new M])());
    $rf = new ReflectionFunction(Closure::bind(fn() => 1, null, Svc::class));
    var_dump($rf->getClosureScopeClass()->getName());
}
p0_scope_after_builtin_fcc();
p0_set_hooks();
p1_extract();
p1_dynamic_frame_builtins();
p1_hooks();
p1_asymmetric();
p1_attributes();
p1_foreach_ref_call();
p1_assert();
p1_closures();
echo "done\n";
