<?php
interface I1 {}
interface I2 extends I1 {}
class K implements I2 {}
class K2 extends K {}
class Other {}
class_alias('K', 'KAlias');
spl_autoload_register(function ($c) { echo "AUTOLOAD $c\n"; });

$k = new K2; $o = new Other; $f = function () {}; $gen = (function () { yield 1; })(); $five = 5; $null = null;
for ($i = 0; $i < 2; $i++) {
    var_dump($k instanceof K, $k instanceof K2, $k instanceof I1, $k instanceof I2, $k instanceof KAlias, $k instanceof Undeclared,
        $k instanceof Closure, $o instanceof K, $f instanceof Closure, $f instanceof K, $gen instanceof Generator, $gen instanceof Iterator,
        $gen instanceof Traversable, $gen instanceof I1, $five instanceof K, $null instanceof K, $k instanceof stdClass);
}
function tk(K $x): K { return $x; }
function tu(K|I1|null $x): ?I1 { return $x; }
function ti(I1&I2 $x) { return 'inter'; }
function tdnf((I1&I2)|Other|null $x) { return 'dnf'; }
function tc(callable $c) { return 'callable'; }
function tit(iterable $i) { return 'it'; }
function tobj(object $o) { return 'obj'; }
function tclo(Closure $c) { return 'clo'; }
function tgen(Generator $g) { return 'gen'; }
function ttr(Traversable $g) { return 'trav'; }
function talias(KAlias $a): KAlias { return $a; }
function tundecl(?Undeclared $u = null) { return 'undecl'; }
function tint(int $i) { return var_export($i, true); }
function tfs(float|string $x) { return var_export($x, true); }
function tbool(bool $b): string { return var_export($b, true); }
class M {
    public function withSelf(self $s): static { return $this; }
    public static function mk(): static { return new static(); }
}
class M2 extends M { public function p(parent $p): self { return $this; } }

for ($i = 0; $i < 2; $i++) {
    echo get_class(tk($k)), get_class(tu($k)), var_export(tu(null), true), ti($k), tdnf($k), tdnf($o), tdnf(null), tc('strlen'), tc($f),
        tit([1]), tit($gen), tobj($o), tobj($f), tclo($f), tgen($gen), ttr($gen), get_class(talias($k)), tundecl(), "\n";
    echo tint('5'), tint(7.0), tfs(5), tfs('5.5'), tbool(1), "\n";
    echo get_class((new M2)->withSelf(new M2)), get_class(M2::mk()), get_class((new M2)->p(new M)), "\n";
    foreach ([fn() => tk($o), fn() => ti(new K2 instanceof K ? $o : $o), fn() => tc('no_such_fn'), fn() => tclo($k), fn() => tgen($k),
              fn() => talias($o), fn() => tundecl($o), fn() => tint('x'), fn() => tu($o), fn() => (new M2)->withSelf(new M),
              fn() => (new M2)->p($o), fn() => tdnf(new K)] as $call) {
        try { $call(); echo "ok\n"; } catch (TypeError $e) { echo preg_replace('/, called in .*/', '', $e->getMessage()), "\n"; }
    }
}
function tv(int ...$n) { return json_encode($n); }
function tvk(K|int ...$n) { return count($n); }
for ($i = 0; $i < 2; $i++) {
    echo tv(1, '2', 3.0), tv(), tv(1, k: '3'), tvk($k, 2, new K), "\n";
    foreach ([fn() => tv(1, 'x'), fn() => tv(1, k: 'y'), fn() => tvk($o), fn() => tvk(1, k: $o)] as $call) {
        try { $call(); echo "ok\n"; } catch (TypeError $e) { echo preg_replace('/, called in .*/', '', $e->getMessage()), "\n"; }
    }
}
