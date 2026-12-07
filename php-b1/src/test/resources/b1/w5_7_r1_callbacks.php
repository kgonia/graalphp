<?php
// W5-7 R1: relative callables in preg_replace_callback_array, array_udiff/uintersect and unserialize_callback_func
// (P2-5); "\Class::method" errors (P1-7)
class M {
    public $k = 'obj';
    static function up($m) { return strtoupper($m[0]); }
    function inst($m) { return $this->k . $m[0]; }
    static function cmp($a, $b) { return $a <=> $b; }
    static function bad() { return []; }
    function t() {
        echo preg_replace_callback_array(['/a/' => 'self::up', '/b/' => ['static', 'up'], '/c/' => 'self::inst'], "abc"), "\n";
        echo json_encode(array_udiff([1, 5, 3], [3], 'self::cmp')), "\n";
        echo json_encode(array_uintersect([1, 5, 3], [3, 5], ['self', 'cmp'])), "\n";
        try { echo preg_replace_callback_array(['/a/' => 'self::nope'], "abc"), "\n"; } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
        try { array_udiff([1], [2], 'self::nope'); } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
        ini_set('unserialize_callback_func', 'self::bad');
        var_dump(unserialize('O:7:"Missing":0:{}'));
    }
}
(new M)->t();
try { array_udiff([1], [2], 'self::cmp'); } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { echo preg_replace_callback_array(['/a/' => 'self::up'], "abc"), "\n"; } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
echo json_encode(array_map('\M::up', [['x']])), "\n";
foreach (['\M::missing', '\M::inst', '\Nope::x'] as $cb) {
    try { array_map($cb, [1]); } catch (Throwable $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
}
