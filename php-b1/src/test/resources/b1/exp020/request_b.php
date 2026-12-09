<?php
// exp020 restoreFrom: request_a and request_b declare the same names with other visibility and values
class Shared {
    protected static $v = 'b-v';
    public static $p = 'b-p';
    protected const C = 'b-c';
    protected static function m() { return 'b-m'; }
    public static function get() { return self::$v . ',' . self::$p . ',' . Shared::$v . ',' . self::C . ',' . self::m() . ',' . Shared::m(); }
    public static function set($x) { self::$v = $x; self::$p = $x; }
}
class SharedChild extends Shared { public static function up() { return parent::$v . ',' . parent::C . ',' . parent::m(); } }
for ($i = 0; $i < 2; $i++) {
    echo Shared::get(), ' ', SharedChild::up(), ' ', Shared::$p, "\n";
    try { echo Shared::$v; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { echo Shared::C; } catch (Error $e) { echo $e->getMessage(), "\n"; }
    try { echo Shared::m(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
    Shared::set("b$i");
}
