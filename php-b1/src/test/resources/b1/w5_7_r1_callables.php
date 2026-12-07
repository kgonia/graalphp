<?php
// W5-7 R1: relative callables (P1-6): shutdown functions and autoloaders keep the resolved method (and $this);
// error and exception handlers are resolved where they run, with the deprecation each time
class Base { static function bload($c) { echo "Base::bload $c\n"; } }
class R extends Base {
    public $tag = 'obj';
    static function go() { echo "R::go ", static::class, "\n"; }
    function inst() { echo "R::inst ", $this->tag, " ", static::class, "\n"; }
    static function load($c) { echo "R::load $c\n"; }
    static function h($no, $str) { echo "R::h $str\n"; return true; }
    static function x($e) { echo "R::x ", $e->getMessage(), "\n"; }
    static function reg() {
        register_shutdown_function("self::go");
        register_shutdown_function(["static", "go"]);
        register_shutdown_function("parent::bload", "shutdown");
        spl_autoload_register("self::load");
        spl_autoload_register(["parent", "bload"]);
        set_error_handler("self::h");
        set_exception_handler("static::x");
    }
    function regInst() {
        register_shutdown_function("self::inst");
        register_shutdown_function([$this, "inst"]);
    }
    static function unreg() { var_dump(spl_autoload_unregister("self::load")); }
    static function list() { foreach (spl_autoload_functions() as $f) echo json_encode($f), "\n"; }
}
class Q extends R {}
Q::reg();
$o = new Q; $o->tag = 'q'; $o->regInst();
R::list();
var_dump(class_exists('Missing1'));
R::unreg();
var_dump(class_exists('Missing2'));
echo $undefined;
echo json_encode(set_error_handler(null)), "\n";
echo json_encode(set_exception_handler(null)), "\n";
set_exception_handler(["Q", "x"]);
throw new Exception("boom");
