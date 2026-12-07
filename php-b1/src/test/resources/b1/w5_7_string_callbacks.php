<?php
namespace NS { class Util { static function up($s) { return strtoupper($s); } } }
namespace {
class M {
    static function cmp($a, $b) { return $a <=> $b; }
    static function dbl($x) { return $x * 2; }
    static function rep($m) { return "<" . $m[0] . ">"; }
    private static function priv($x) { return $x + 100; }
    function inst($x) { return $x + 1; }
    static function viaSelf() { return array_map('self::dbl', [1, 2]); }
    static function viaStatic() { return array_map('static::dbl', [3]); }
    static function callPriv() { return array_map('M::priv', [1]); }
}
class N extends M { static function dbl($x) { return $x * 3; } static function viaParent() { return array_map('parent::dbl', [5]); } }
$a = [3, 1, 2]; usort($a, 'M::cmp'); echo implode(",", $a), "\n";
echo implode(",", array_map('M::dbl', [1, 2, 3])), "\n";
echo implode(",", array_map('\M::dbl', [4])), "\n";
echo preg_replace_callback('/b/', 'M::rep', "abc"), "\n";
echo call_user_func('M::dbl', 21), "\n";
echo call_user_func_array('m::DBL', [5]), "\n";
echo implode(",", array_filter([1, 2, 3, 4], 'M::dbl')), "\n";
echo implode(",", array_map('NS\Util::up', ['x'])), "\n";
var_dump(is_callable('M::dbl'), is_callable('M::nope'), is_callable('Nope::x'), is_callable('M::priv'), is_callable('M::inst'));
echo implode(",", M::viaSelf()), "|", implode(",", N::viaStatic()), "|", implode(",", N::viaParent()), "|", implode(",", M::callPriv()), "\n";
$k = ['b' => 1, 'a' => 2]; uksort($k, 'strcmp'); uasort($k, 'M::cmp'); echo json_encode($k), "\n";
try { array_map('M::nope', [1]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { array_map('Nope::x', [1]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { usort($a, 'M::priv'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { echo implode(",", array_map('M::inst', [1])), "\n"; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
$f = 'M::dbl'; echo $f(7), "\n";
spl_autoload_register('Loader::load'); class Loader { static function load($c) { echo "load $c\n"; } } class_exists('Zzz');
register_shutdown_function('M::dbl', 1);
echo array_reduce([1, 2, 3], 'Sum::add', 0), "\n"; class Sum { static function add($c, $i) { return $c + $i; } }
}
