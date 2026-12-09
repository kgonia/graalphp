<?php
// exp020 restoreFrom: request_a and request_b declare the same names with other visibility and values
class Shared {
    public static $v = 'a-v';
    private static $p = 'a-p';
    public const C = 'a-c';
    public static function m() { return 'a-m'; }
    public static function get() { return self::$v . ',' . self::$p . ',' . Shared::$v . ',' . self::C . ',' . self::m() . ',' . Shared::m(); }
    public static function set($x) { self::$v = $x; self::$p = $x; }
}
class SharedChild extends Shared { public static function up() { return parent::$v . ',' . parent::C . ',' . parent::m(); } }
for ($i = 0; $i < 2; $i++) {
    echo Shared::get(), ' ', SharedChild::up(), ' ', Shared::$v, Shared::C, Shared::m(), "\n";
    Shared::set("a$i");
}
$x = 'a-ref';
Shared::$v = &$x;
echo Shared::get(), "\n";
