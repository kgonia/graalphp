<?php
class_alias('Closure', 'CA');
class_alias('Generator', 'GA');
class_alias('ArrayObject', 'AO');
interface Marker {}
class_alias('Marker', 'MarkerAlias');
class Impl implements Marker {}
$f = fn() => 1; $g = (function () { yield 1; })(); $ao = new ArrayObject([]); $i = new Impl;
for ($n = 0; $n < 2; $n++) {
    var_dump($f instanceof CA, $f instanceof Closure, $g instanceof GA, $g instanceof Closure, $ao instanceof AO, $ao instanceof Countable,
        $i instanceof MarkerAlias, $i instanceof Marker, $f instanceof GA, $g instanceof CA, 'str' instanceof CA, null instanceof GA);
}
function tca(CA $c): CA { return $c; }
function tga(GA $g) { return 'ga'; }
function tmk(MarkerAlias $m): Marker { return $m; }
for ($n = 0; $n < 2; $n++) {
    echo get_class(tca($f)), tga($g), get_class(tmk($i)), "\n";
    foreach ([fn() => tca($g), fn() => tga($f), fn() => tmk($ao)] as $c) {
        try { $c(); echo "ok\n"; } catch (TypeError $e) { echo preg_replace('/, called in .*/', '', $e->getMessage()), "\n"; }
    }
}
