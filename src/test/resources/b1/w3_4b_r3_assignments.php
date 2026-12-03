<?php
class StaticR3 {
    public static $s = 1;
    public static int $typed = 1;
    static function run() {
        self::$s = 1;
        try { static::$s = $undef; } catch (Exception $e) { echo 'late static: ', $e->getMessage(), "\n"; }
        var_dump(static::$s);
    }
}
class MagicR3 {
    function __set($k, $v) { echo "BAD __set\n"; }
}
class OffsetR3 implements ArrayAccess {
    function offsetExists($k): bool { return false; }
    function offsetGet($k): mixed { return null; }
    function offsetSet($k, $v): void { echo "BAD offsetSet\n"; }
    function offsetUnset($k): void {}
}
set_error_handler(function ($n, $s) { throw new ErrorException($s); });
try { StaticR3::$s = $undef; } catch (Exception $e) { echo 'static top: ', $e->getMessage(), "\n"; }
var_dump(StaticR3::$s);
try { StaticR3::$typed = $undef; } catch (Exception $e) { echo 'typed: ', $e->getMessage(), "\n"; }
var_dump(StaticR3::$typed);
try { $x = $y = $undef; } catch (Exception $e) { echo 'chain top: ', $e->getMessage(), "\n"; }
try { var_dump($x); } catch (Exception $e) { echo 'outer: ', $e->getMessage(), "\n"; }
var_dump($y);
$o = new MagicR3;
try { $o->p = $undef; } catch (Exception $e) { echo 'magic top: ', $e->getMessage(), "\n"; }
$a = new OffsetR3;
try { $a['p'] = $undef; } catch (Exception $e) { echo 'offset top: ', $e->getMessage(), "\n"; }
function assignments() {
    StaticR3::$s = 1;
    try { StaticR3::$s = $undef; } catch (Exception $e) { echo 'static fn: ', $e->getMessage(), "\n"; }
    var_dump(StaticR3::$s);
    try { $x = $y = $undef; } catch (Exception $e) { echo 'chain fn: ', $e->getMessage(), "\n"; }
    try { var_dump($x); } catch (Exception $e) { echo 'outer: ', $e->getMessage(), "\n"; }
    var_dump($y);
    $o = new MagicR3;
    try { $o->p = $undef; } catch (Exception $e) { echo 'magic fn: ', $e->getMessage(), "\n"; }
    $a = new OffsetR3;
    try { $a['p'] = $undef; } catch (Exception $e) { echo 'offset fn: ', $e->getMessage(), "\n"; }
}
assignments();
StaticR3::run();
