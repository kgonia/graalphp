<?php
// W3-2: B1GeneratorLowerer splits an expression at each yield inside its operands. One generator per kind of
// expression and statement that can hold a yield; the driver sends every yielded value straight back, so each
// result shows the evaluation order around the suspension points. PHP 8.5.13's output.
class Box {
    public $v;
    public $list = [];
    public static $s = 'static';
    function __construct($v = 0) { $this->v = $v; }
    function add($x) { return $this->v + $x; }
    function __destruct() { echo "~Box{$this->v}\n"; }
}
function pair($a, $b) { return "$a/$b"; }
function bump(&$x) { $x++; return $x; }

// Expressions.
function g_concat() { $a = 'a'; return $a . (yield 'b') . (yield 'c'); }
function g_deferred_left() { $x = 10; return $x - (yield 3); }
function g_compare() { return (yield 1) < (yield 2); }
function g_identical() { $x = 'x'; return $x === (yield 'x'); }
function g_and() { return (yield 1) && (yield 0); }
function g_or() { return (yield 0) || (yield 'r'); }
function g_coalesce() { $a = null; return $a ?? (yield 'c'); }
function g_elvis() { return (yield '') ?: (yield 'fallback'); }
function g_choose() { return (yield 1) ? (yield 'yes') : (yield 'no'); }
function g_builtin() { return str_repeat((yield 'r'), (yield 2)); }
function g_call() { return pair((yield 1), (yield 2)); }
function g_byref_call() { $a = [1]; $n = bump($a[(yield 0)]); return $n . ':' . $a[0]; }
function g_method() { $b = new Box(5); return $b->add((yield 1)); }
function g_receiver() { return (yield new Box(6))->add(1); }
function g_new() { $b = new Box((yield 7)); return $b->v; }
function g_property() { return (yield new Box(8))->v; }
function g_quiet_property() { return isset((yield new Box(9))->v); }
function g_dim() { $a = ['x' => 1, 'y' => 2]; return $a[(yield 'y')]; }
function g_nested_dim() { $a = ['x' => ['y' => 'xy']]; return $a[(yield 'x')][(yield 'y')]; }
function g_array() { return [(yield 'k1') => (yield 'v1'), 'k2' => (yield 'v2'), (yield 'v3')]; }
function g_array_ref() { $x = 1; $a = [&$x, (yield 2)]; $a[0] = 9; return $x . ':' . $a[1]; }
function g_cast() { return (int) (yield '42'); }
function g_string_cast() { return (string) (yield 3.5); }
function g_not() { return !(yield 0); }
function g_isset() { $a = ['p' => 1]; return isset($a[(yield 'p')]); }
function g_increment_place() { $a = ['n' => 1]; $a[(yield 'n')]++; return $a['n']; }
function g_update() { $x = 1; $x += (yield 5); return $x; }
function g_update_place() { $a = ['n' => 'a']; $a[(yield 'n')] .= (yield 'b'); return $a['n']; }
function g_update_property() { $b = new Box(2); $b->v *= (yield 21); return $b->v; }
function g_assign() { return pair($x = (yield 'as'), $x); }
function g_instanceof() { return (yield new Box(3)) instanceof Box; }
function g_convert() { return implode(',', (array) (yield 'conv')); }
function g_float_convert() { return (float) (yield '2.5'); }
function g_eval() { return eval((yield 'return 6 * 7;')); }
function g_static_property() { return Box::$s . (yield '!'); }
function g_closure_call() { $f = function ($x) { return $x * 2; }; return $f((yield 21)); }
function g_dynamic_call() { return ((yield 'pair'))('d', 'c'); }
function g_forward() { return call_user_func_array('pair', (yield ['f', 'w'])); }

// Statements.
function g_write() { $x = (yield 'w'); return $x; }
function g_echo() { echo (yield 'echoed'), "\n"; }
function g_evaluate() { (yield 'discarded'); return 'evaluated'; }
function g_raise() { throw new Exception((yield 'raised')); }
function g_return() { return (yield 'returned'); }
function g_write_property() { $b = new Box(0); $b->v = (yield 11); return $b->v; }
function g_write_named_property() { $b = new Box(0); $b->{(yield 'v')} = (yield 13); return $b->v; }
function g_write_static() { Box::$s = (yield 'ws'); return Box::$s; }
function g_write_dim() { $a = []; $a[(yield 'k')][(yield 'j')] = (yield 'v'); return $a['k']['j']; }
function g_write_dim_append() { $a = [1]; $a[] = (yield 2); return implode(',', $a); }
function g_bind() { $a = ['k' => 1]; $r = &$a[(yield 'k')]; $r = 5; return $a['k']; }
function g_unset() { $a = ['k' => 1, 'j' => 2]; unset($a[(yield 'k')]); return implode(',', array_keys($a)); }
function g_coalesce_dim() { $a = []; $a[(yield 'k')] ??= (yield 'd'); return $a['k']; }
function g_if() { if ((yield 1)) return 'then'; return 'else'; }
function g_while() { $i = 0; while ((yield $i) < 2) $i++; return $i; }
function g_foreach() { $s = ''; foreach ((yield ['a', 'b']) as $v) $s .= $v; return $s; }

function drive($name) {
    echo "-- $name\n";
    $gen = $name();
    try {
        while ($gen->valid()) {
            $value = $gen->current();
            echo '  yield ';
            var_dump(is_object($value) ? get_object_vars($value) : $value);
            $gen->send($value);
        }
        echo '  return ';
        var_dump($gen->getReturn());
    } catch (Exception $e) {
        echo '  threw ', $e->getMessage(), "\n";
    }
}

foreach (['g_concat', 'g_deferred_left', 'g_compare', 'g_identical', 'g_and', 'g_or', 'g_coalesce', 'g_elvis',
          'g_choose', 'g_builtin', 'g_call', 'g_byref_call', 'g_method', 'g_receiver', 'g_new', 'g_property',
          'g_quiet_property', 'g_dim', 'g_nested_dim', 'g_array', 'g_array_ref', 'g_cast', 'g_string_cast', 'g_not',
          'g_isset', 'g_increment_place', 'g_update', 'g_update_place', 'g_update_property',
          'g_assign', 'g_instanceof', 'g_convert', 'g_float_convert', 'g_eval', 'g_static_property',
          'g_closure_call', 'g_dynamic_call', 'g_forward',
          'g_write', 'g_echo', 'g_evaluate', 'g_raise', 'g_return', 'g_write_property',
          'g_write_named_property', 'g_write_static', 'g_write_dim', 'g_write_dim_append', 'g_bind', 'g_unset',
          'g_coalesce_dim', 'g_if', 'g_while', 'g_foreach'] as $name) {
    drive($name);
}
echo "done\n";
