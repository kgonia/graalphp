<?php
// Milestone B1 W3-3a fixes: D17 ownership and edge cases of the shared builtins, as PHP 8.5.13 prints them.
// The script ends with output buffers open: the request's shutdown runs their handlers.

class Logged {
    public static $log = [];
    public $name;
    function __construct($name) { $this->name = $name; }
    function __destruct() { echo "[destruct {$this->name}]"; }
}
// (B1 has no inheritance yet: each logged class declares the same constructor and destructor)

// ---- ob_* handlers that throw, fail or return what can't be a string

class Thrower {
    public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; }
    public $calls = 0;
    function __invoke($buffer, $phase) {
        $this->calls++;
        Logged::$log[] = "call {$this->calls} phase $phase " . json_encode($buffer);
        if ($this->calls == 1) throw new Exception("boom");
        return "<" . $buffer . ">";
    }
}

echo "-- handler throws in ob_end_flush\n";
ob_start(new Thrower("t1"));
echo "one\n";
try { ob_end_flush(); } catch (Exception $e) { echo "caught ", $e->getMessage(), " level=", ob_get_level(), "\n"; }
echo implode("\n", Logged::$log), "\n";
Logged::$log = [];

echo "-- handler throws in ob_flush: disabled, later output passes by\n";
ob_start(new Thrower("t2"));
echo "two\n";
try { ob_flush(); } catch (Exception $e) { echo "caught ", $e->getMessage(), " level=", ob_get_level(), "\n"; }
echo "three\n";
$contents = ob_get_contents();
ob_end_flush();
echo "contents=", json_encode($contents), " level=", ob_get_level(), "\n";
echo implode("\n", Logged::$log), "\n";
Logged::$log = [];

echo "-- handler throws in ob_get_clean\n";
ob_start(new Thrower("t3"));
echo "four\n";
try { $got = ob_get_clean(); echo "got ", json_encode($got), "\n"; }
catch (Exception $e) { echo "caught ", $e->getMessage(), " level=", ob_get_level(), "\n"; }
echo implode("\n", Logged::$log), "\n";
Logged::$log = [];

echo "-- handler returns false: disabled\n";
ob_start();
ob_start(function ($buffer) { Logged::$log[] = "false handler " . json_encode($buffer); return false; });
echo "five";
ob_flush();
echo "six";
$inner = ob_get_contents();
ob_end_flush();
$outer = ob_get_clean();
echo json_encode($inner), " ", json_encode($outer), "\n";
echo implode("\n", Logged::$log), "\n";
Logged::$log = [];

class NotAString {}
echo "-- handler returns an object without __toString\n";
ob_start(function ($buffer) { return new NotAString(); });
echo "seven";
try { ob_end_flush(); } catch (Error $e) { echo "caught ", $e->getMessage(), " level=", ob_get_level(), "\n"; }

class Stringy { function __toString(): string { return "stringy"; } }
echo "-- handler returns null, an int, a float, a Stringable\n";
foreach ([fn($b) => null, fn($b) => 42, fn($b) => 1.5, fn($b) => new Stringy()] as $handler) {
    ob_start($handler);
    echo "eight";
    ob_end_flush();
    echo "|";
}
echo "\n";

// named arguments reach a B1 builtin through call_user_func_array()'s string keys (B1 lowers no name: syntax yet)
echo "-- ob_start() with chunk_size by name\n";
ob_start();
call_user_func_array('ob_start', ['chunk_size' => 16]);
echo str_repeat("a", 20);
$length = ob_get_length();
$level = ob_get_level();
ob_end_clean();
$flushed = ob_get_clean();
echo strlen($flushed), " length=", $length, " level=", $level, "\n";
ob_start();
call_user_func_array('ob_start', ['chunk_size' => 4, 'callback' => fn($b, $phase) => "<$phase:$b>"]);
foreach (['ab', 'cdef', 'g'] as $piece) echo $piece;
ob_end_flush();
echo ob_get_clean(), "\n";

echo "-- ob_start('Class::method')\n";
class Upper { static function apply($b) { return strtoupper($b); } }
ob_start('Upper::apply');
echo "static method handler";
ob_end_flush();
echo "\n";

// ---- callbacks that clear the variables their own callable or arguments came from

class Replacer {
    public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; }
    public static $self;
    function __invoke($m) { Replacer::$self = null; Logged::$log[] = "call"; return "x"; }
}
echo "-- preg_replace_callback whose callback clears its own variable\n";
Replacer::$self = new Replacer("replacer");
echo preg_replace_callback('/a/', Replacer::$self, 'banana'), "\n";
echo implode(",", Logged::$log), "\n";
Logged::$log = [];

echo "-- preg_replace_callback_array whose callback clears the pattern array\n";
class Patterns { public static $map; }
Patterns::$map = [
    '/a/' => function ($m) { Patterns::$map = null; return 'A'; },
    '/n/' => fn($m) => 'N',
];
echo preg_replace_callback_array(Patterns::$map, 'banana'), " ", json_encode(Patterns::$map), "\n";

echo "-- preg_replace_callback returning an object without __toString\n";
try { echo preg_replace_callback('/a/', fn($m) => new NotAString(), 'banana'), "\n"; }
catch (Error $e) { echo "caught ", $e->getMessage(), "\n"; }

// a PHP exception's trace holds the call's arguments: each case drops $e before the variable it watches
class BadString { function __toString(): string { throw new Exception("no string"); } }
class LoggedString { public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; } function __toString(): string { return "a"; } }
echo "-- preg_grep over an element whose __toString throws\n";
$kept = new LoggedString("grep");
try { var_dump(preg_grep('/a/', ['a', $kept, new BadString()])); }
catch (Exception $e) { echo "caught ", $e->getMessage(), "\n"; }
unset($e, $kept);
echo " after unset\n";

echo "-- usort whose comparison returns false, then an object\n";
class Weight { public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; } }
$values = [3, 1, 2];
$round = 0;
usort($values, function ($a, $b) use (&$round) {
    $round++;
    return $round % 2 == 1 ? false : new Weight("w$round");
});
echo "\n", json_encode($values), "\n";

echo "-- array_walk whose callback clears its \$arg\n";
class Walk { public static $arg; }
Walk::$arg = new Logged("arg");
$items = [1, 2, 3];
array_walk($items, function (&$v, $k, $arg) { Walk::$arg = null; $v = $v * 10 . $arg->name; }, Walk::$arg);
echo " after walk\n", json_encode($items), "\n";

echo "-- array builtins whose element conversion throws\n";
$kept = new Logged("combine");
try { array_combine(['k', new BadString()], [$kept, 2]); } catch (Exception $e) { echo "caught ", $e->getMessage(), "\n"; }
unset($e, $kept);
echo " after unset\n";
$kept = new Logged("fill");
try { array_fill_keys(['k', new BadString()], $kept); } catch (Exception $e) { echo "caught ", $e->getMessage(), "\n"; }
unset($e, $kept);
echo " after unset\n";
$kept = new LoggedString("diff");
try { array_diff([$kept, new BadString()], ['x']); } catch (Exception $e) { echo "caught ", $e->getMessage(), "\n"; }
unset($e, $kept);
echo " after unset\n";
$kept = new LoggedString("unique");
try { array_unique([$kept, new BadString()]); } catch (Exception $e) { echo "caught ", $e->getMessage(), "\n"; }
unset($e, $kept);
echo " after unset\n";

// ---- str_replace over array subjects

echo "-- str_replace of an array of mixed subjects\n";
var_dump(str_replace('a', 'X', ['k' => 'abc', 2 => new Stringy(), 3 => 7, 4 => null, 5 => 1.5, 6 => true]));
var_dump(str_replace('a', 'X', [[1, 'a'], 'a']));
$kept = new LoggedString("subject");
try { var_dump(str_replace('a', 'X', [$kept, new NotAString()])); }
catch (Error $e) { echo "caught ", $e->getMessage(), "\n"; }
unset($e, $kept);
echo " after unset\n";
var_dump(str_ireplace(['A', 'b'], ['1', '2'], ['ab', new Stringy()], $count), $count);

class Counted { public static $n = 0; function __toString(): string { Counted::$n++; return "a"; } }
echo "-- str_replace skips empty subjects and stops once nothing is left\n";
var_dump(str_replace([[1], new Counted()], 'X', ['', 'bab', '']));
echo Counted::$n, "\n";
var_dump(str_replace(['ab', new Counted()], '', 'ab'), Counted::$n);
var_dump(str_replace(['', new Counted()], [new Counted(), 'Q'], 'xa'), Counted::$n);

echo "-- strtr's \$from must be an array\n";
foreach ([5, 'x', 1.5, null, true] as $from) {
    try { strtr('abc', $from); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
}

// ---- range(), extensions, mbstring, is_a

echo "-- range steps\n";
foreach ([[0, 10, -2], [10, 0, 2], [10, 0, -2], [0, 10, PHP_INT_MIN], [5, 5, PHP_INT_MIN], [0, 0, -1],
          [5, 5, 100], [0, 5, 5], [0, 5, 6], [5, 0, PHP_INT_MAX], [1, 1, 0], [3, 1, -1], [-5, 5, -PHP_INT_MAX]] as $case) {
    $a = $case[0];
    $b = $case[1];
    $s = $case[2];
    try { echo "range($a, $b, $s) = ", json_encode(range($a, $b, $s)), "\n"; }
    catch (ValueError $e) { echo "range($a, $b, $s): ", $e->getMessage(), "\n"; }
}

echo "-- extensions\n";
foreach (['mbstring', 'MBString', 'Core', 'standard', 'pcre', 'json', 'ctype', 'date', 'hash', 'spl', 'opcache', 'nope', ''] as $name) {
    echo json_encode($name), " ", var_export(extension_loaded($name), true), " ", var_export(phpversion($name) !== false, true), "\n";
}

echo "-- mb_internal_encoding\n";
var_dump(mb_internal_encoding(), mb_internal_encoding('ASCII'), mb_internal_encoding());
var_dump(mb_strlen("h\xc3\xa9llo"), mb_substr("h\xc3\xa9llo", 1, 2), mb_strtoupper("h\xc3\xa9llo"));
var_dump(mb_strtolower("HeLLo \xc3\x89"), mb_ord("\xc3\xa9"), mb_ord("A"), mb_chr(233), mb_chr(65),
    mb_check_encoding("h\xc3\xa9llo"), mb_scrub("h\xc3\xa9"));
var_dump(mb_internal_encoding('utf8'), mb_internal_encoding(), mb_strlen("h\xc3\xa9llo"), mb_internal_encoding(null));

echo "-- is_a and is_subclass_of of Closure\n";
var_dump(is_a('Closure', 'Closure', true), is_a('closure', 'CLOSURE', true), is_subclass_of('Closure', 'Closure', true),
    is_a('Closure', 'stdClass', true), is_a('Closure', 'Closure'));

// ---- Neon round 2: callbacks reached through a reference, destructors that throw while a builtin lets go, inputs
// whose conversion clears their variables

function chain($e) {
    $names = [];
    for (; $e; $e = $e->getPrevious()) $names[] = $e->getMessage();
    return implode(' <- ', $names);
}

// a builtin resolves its callback once and doesn't count the object it binds (zend_fcall_info_cache): a call that
// drops that object's last variable through a reference destructs and frees it there (the object its property
// holds goes too), and the later calls still reach it
class Part { public $name; function __construct($name) { $this->name = $name; } function __destruct() { Logged::$log[] = "part {$this->name}"; } }
class Receiver {
    public static $cb;
    public $name; public $part;
    function __construct($name) { $this->name = $name; $this->part = new Part($name); }
    function __destruct() { Logged::$log[] = "destruct {$this->name}"; }
    public $calls = 0;
    function m($a = null, $b = null) { global $obj; $this->calls++; $obj = null; Logged::$log[] = "m {$this->name} {$this->calls}"; return 'x'; }
    function cmp($a, $b) { global $obj; $this->calls++; $obj = null; Logged::$log[] = "cmp {$this->name} {$this->calls}"; return $a > $b ? 1 : ($a < $b ? -1 : 0); }
    function walk(&$v, $k) { global $obj; $this->calls++; $obj = null; Logged::$log[] = "walk {$this->name} {$this->calls}"; $v = $v * 10; }
    function ob($buffer, $phase) { global $obj; $this->calls++; $obj = null; Logged::$log[] = "ob {$this->name} {$this->calls}"; return "<{$this->name} {$this->calls}:$buffer>"; }
    function __invoke($m) { $this->calls++; Receiver::$cb = null; Logged::$log[] = "invoke {$this->name} {$this->calls}"; return 'y'; }
}
echo "-- callbacks whose call drops the object they bind through a reference\n";
$obj = new Receiver("pcre");
echo preg_replace_callback('/a/', [&$obj, 'm'], 'aaa'), " ", json_encode($obj), "\n";
$obj = new Receiver("map");
echo json_encode(array_map([&$obj, 'm'], [1, 2, 3])), "\n";
$obj = new Receiver("filter");
echo json_encode(array_filter([1, 2], [&$obj, 'm'])), "\n";
$obj = new Receiver("walk");
$items = [1, 2, 3];
array_walk($items, [&$obj, 'walk']);
echo json_encode($items), "\n";
$obj = new Receiver("usort");
$items = [3, 1, 2];
usort($items, [&$obj, 'cmp']);
echo json_encode($items), "\n";
$obj = new Receiver("ob");
ob_start();
ob_start([&$obj, 'ob'], 4);
echo "abcd";
echo "efgh";
ob_end_flush();
echo ob_get_clean(), "\n";
Receiver::$cb = new Receiver("static");
echo preg_replace_callback_array(['/a/' => &Receiver::$cb, '/b/' => fn($m) => 'B'], 'aab'), " ", json_encode(Receiver::$cb), "\n";
echo implode(",", Logged::$log), "\n";
Logged::$log = [];

echo "-- call_user_func() and call_user_func_array() hold the object for the call\n";
$obj = new Receiver("cuf");
call_user_func([&$obj, 'm']);
$obj = new Receiver("cufa");
call_user_func_array([&$obj, 'm'], [1]);
echo implode(",", Logged::$log), "\n";
Logged::$log = [];

// the builtin's arguments come from an array the callback clears, so the builtin's own hold is the last: the
// destructor's exception chains onto the callback's (made beforehand, its trace holds none of the call's arguments)
class Dropper {
    public static $ex;
    public $name; function __construct($name) { $this->name = $name; }
    function __destruct() { Logged::$log[] = "destruct {$this->name}"; throw new Exception("dtor {$this->name}"); }
    function __invoke($a = null, $b = null) { global $args; $args = null; throw Dropper::$ex; }
}
echo "-- a destructor that throws while the builtin releases its callback\n";
foreach (['preg_replace_callback', 'array_walk', 'usort', 'array_map', 'array_filter', 'array_reduce', 'array_find', 'ob_start'] as $name) {
    Dropper::$ex = new Exception("inner $name");
    $items = [2, 1];
    if ($name == 'preg_replace_callback') $args = ['/a/', new Dropper($name), 'a'];
    elseif ($name == 'array_walk' || $name == 'usort') $args = [&$items, new Dropper($name)];
    elseif ($name == 'array_map') $args = [new Dropper($name), $items];
    elseif ($name == 'ob_start') $args = [new Dropper($name)];
    else $args = [$items, new Dropper($name)];
    try {
        call_user_func_array($name, $args);
        if ($name == 'ob_start') { echo "x"; ob_end_flush(); }
    } catch (Exception $e) { echo $name, ": ", chain($e), "\n"; }
    unset($e);
    echo "  ", implode(",", Logged::$log), "\n";
    Logged::$log = [];
}
Dropper::$ex = null;

class Result {
    public $name; public $fails; function __construct($name, $fails) { $this->name = $name; $this->fails = $fails; }
    function __destruct() { Logged::$log[] = "destruct {$this->name}"; throw new Exception("dtor {$this->name}"); }
    function __toString(): string { if ($this->fails) throw new Exception("tostring {$this->name}"); return "<converted {$this->name}>"; }
}
echo "-- an output handler's result whose destructor throws: its bytes pass on, then the throw\n";
ob_start();
ob_start(fn($b) => new Result("ok", false));
echo "x";
try { ob_end_flush(); } catch (Exception $e) { echo chain($e); }
unset($e);
ob_start(fn($b) => new Result("bad", true));
echo "y";
try { ob_end_flush(); } catch (Exception $e) { echo " ", chain($e); }
unset($e);
$got = ob_get_clean();
echo json_encode($got), "\n";
echo implode(",", Logged::$log), "\n";
Logged::$log = [];
echo "-- preg_replace_callback's result whose destructor throws\n";
try { echo preg_replace_callback('/a/', fn($m) => new Result("pcre ok", false), 'bab'), "\n"; } catch (Exception $e) { echo chain($e), "\n"; }
unset($e);
try { echo preg_replace_callback('/a/', fn($m) => new Result("pcre bad", true), 'bab'), "\n"; } catch (Exception $e) { echo chain($e), "\n"; }
unset($e);
echo implode(",", Logged::$log), "\n";
Logged::$log = [];

// an element's __toString clears the variable (or the argument array) the builtin's input came from: the builtin
// holds its input meanwhile, as php-src's call frame does
class Killer {
    public static $v;
    public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; }
    function __toString(): string { Killer::$v = null; return "k"; }
}
echo "-- array_fill_keys whose key's conversion clears the value's variable\n";
Killer::$v = new Killer("value");
$r = array_fill_keys([new Killer("key")], Killer::$v);
echo count($r), " ", $r['k']->name, "\n";
unset($r);
echo " after\n";

class Clearer {
    public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; }
    function __toString(): string { global $args; $args = null; return "k"; }
}
echo "-- builtins whose input's conversion clears the array their arguments came from\n";
$args = [[new Clearer("fill key"), 'b'], new Clearer("fill value")];
$r = call_user_func_array('array_fill_keys', $args);
echo count($r), " ", $r['k']->name, " ", $r['b']->name, "\n";
unset($r);
echo " after\n";
$args = [[new Clearer("combine key"), 'b'], [new Clearer("combine value"), 2]];
$r = call_user_func_array('array_combine', $args);
echo count($r), " ", $r['k']->name, " ", $r['b'], "\n";
unset($r);
echo " after\n";
$args = [[new Clearer("diff"), 'b', 'c'], ['b']];
$r = call_user_func_array('array_diff', $args);
echo json_encode(array_keys($r)), "\n";
unset($r);
echo " after\n";
$args = [['b', 'k', 'c'], [new Clearer("intersect"), 'c']];
$r = call_user_func_array('array_intersect', $args);
echo json_encode($r), "\n";
unset($r);
echo " after\n";
$args = [[new Clearer("unique"), 'b', 'k', 'b']];
$r = call_user_func_array('array_unique', $args);
echo json_encode(array_keys($r)), "\n";
unset($r);
echo " after\n";
$args = [[new Clearer("search"), 'b'], ['1', new Clearer("replacement")], 'kbk'];
echo call_user_func_array('str_replace', $args), "\n";
echo " after\n";
$args = ['ab', ['a' => new Clearer("pair"), 'b' => 'c']];
echo call_user_func_array('strtr', $args), "\n";
echo " after\n";

echo "-- array_keys() skipping \$filter_value by name\n";
try { var_dump(call_user_func_array('array_keys', ['array' => [1, 2], 'strict' => true])); }
catch (ArgumentCountError $e) { echo "ArgumentCountError: ", $e->getMessage(), "\n"; }
unset($e);
var_dump(call_user_func_array('array_keys', ['array' => [1, 2, '1'], 'filter_value' => 1, 'strict' => true]));

// ---- Neon round 3: a builtin checks its callback and pins the object it binds in one step, so a later argument's
// __toString, a deprecation an output handler sees or a collection can't change what its calls reach; ob_start()
// checks its handler only after chunk_size and flags; a collection keeps a pinned object's scalars; the arguments of
// call_user_func_array() whose conversion clears $args

// (php-src's later calls read the freed object: its destructor allocates nothing, or the memory could be reused)
class R3Recv {
    public $name; public $n = 7;
    function __construct($name) { $this->name = $name; }
    function __destruct() { echo "[destruct {$this->name}]"; }
    function m($m) { return "<" . ($this instanceof R3Recv ? "R3Recv" : "other") . " {$this->name} {$this->n}>"; }
}
class R3Other { function __destruct() { echo "[destruct other]"; } function m($m) { return "<R3Other>"; } }
// destructed while an output handler runs, whose own output php-src would swallow: logged instead
class R3Handler {
    public $name;
    function __construct($name) { $this->name = $name; }
    function __destruct() { Logged::$log[] = "destruct {$this->name}"; }
    function keep($v) { return $v > 1; }
    function ob($buffer, $phase) { return "<{$this->name}:$buffer>"; }
}
class R3HandlerOther { function __destruct() { Logged::$log[] = "destruct other"; } function ob($buffer, $phase) { return "<R3HandlerOther:$buffer>"; } }
class R3Subject {
    public $mode; function __construct($mode) { $this->mode = $mode; }
    function __toString(): string {
        global $obj, $args;
        if ($this->mode == 'null') $obj = null;
        elseif ($this->mode == 'other') $obj = new R3Other();
        else { $args = null; $obj = null; }
        return 'aXa';
    }
}
// a double free hands one object id out twice
function r3ids() {
    $a = new stdClass; $b = new stdClass; $c = new stdClass;
    return count(array_unique([spl_object_id($a), spl_object_id($b), spl_object_id($c)])) . "/3 ids";
}
echo "-- preg_replace_callback whose subject's __toString drops or replaces the callback's object\n";
$obj = new R3Recv("cleared");
echo preg_replace_callback('/a/', [&$obj, 'm'], new R3Subject('null')), " ", r3ids(), "\n";
$obj = new R3Recv("replaced");
echo preg_replace_callback('/a/', [&$obj, 'm'], new R3Subject('other')), " ", r3ids(), "\n";
$obj = null;
$obj = new R3Recv("cufa");
$args = ['/a/', [&$obj, 'm'], new R3Subject('args')];
echo call_user_func_array('preg_replace_callback', $args), " ", r3ids(), "\n";

echo "-- ob_start whose chunk_size deprecation runs a chunked handler that drops or replaces the object\n";
function r3chunk($buffer, $phase) {
    global $obj, $mode;
    if ($mode == 'null') $obj = null;
    elseif ($obj instanceof R3Handler) $obj = new R3HandlerOther();
    return $buffer;
}
foreach (['null', 'other'] as $mode) {
    ob_start('r3chunk', 1);
    $obj = new R3Handler("ob $mode");
    $started = ob_start([&$obj, 'ob'], null);
    echo "body";
    if ($started) ob_end_flush();
    ob_end_flush();
    echo "\n";
    var_dump($started);
    $obj = null;
    echo implode(",", Logged::$log), "\n";
    Logged::$log = [];
}
echo "-- ob_start with invalid handlers\n";
var_dump(ob_start('r3_no_such_function'), ob_start([null, 'ob']), ob_start([new R3HandlerOther, 'nope']), ob_get_level());
Logged::$log = [];

echo "-- array_filter whose mode's deprecation runs a chunked handler that drops the object\n";
function r3drop($buffer, $phase) { global $obj; $obj = null; return $buffer; }
$obj = new R3Handler("filter");
ob_start('r3drop', 1);
$kept = array_filter([1, 2, 3], [&$obj, 'keep'], null);
ob_end_flush();
echo json_encode($kept), " ", implode(",", Logged::$log), "\n";
Logged::$log = [];

echo "-- a collection mid-call keeps the scalars of the object the callback binds\n";
class Cyc5 {
    public $self; public $n = 'C5';
    function m($m) { global $cyc; $cyc = null; gc_collect_cycles(); return $this->n . $m[0]; }
    function __destruct() { echo "[dtor Cyc5]"; }
}
$cyc = new Cyc5;
$cyc->self = $cyc;
echo preg_replace_callback('/\d/', [&$cyc, 'm'], '12'), " ", r3ids(), "\n";

echo "-- a typed property's reference outlives the object a callback's call drops\n";
class R3Typed {
    public int $n = 5; public $name = "typed";
    function m($m) { global $obj, $r; $obj = null; $r = "not-an-int"; return "[" . var_export($this->n, true) . "]"; }
    function __destruct() { echo "[dtor R3Typed]"; }
}
$obj = new R3Typed;
$r = &$obj->n;
try { echo preg_replace_callback('/a/', [&$obj, 'm'], 'a'), "\n"; }
catch (TypeError $e) { echo "TypeError: ", $e->getMessage(), "\n"; }
var_dump($r);
unset($r, $e);

class R3Item {
    public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; }
    function __toString(): string { return "<{$this->name}>"; }
}
class R3Pattern { function __destruct() { echo "[destruct pattern]"; } function __toString(): string { global $args; $args = null; return "/k/"; } }
echo "-- call_user_func_array whose argument's or element's __toString clears \$args\n";
$args = [['k', new R3Item("search")], ['1', new R3Item("replace")], new Clearer("subject")];
echo call_user_func_array('str_replace', $args), " ", r3ids(), "\n";
$args = [[new Clearer("search element"), 'b'], 'X', [new R3Item("subject element"), 'kb']];
echo json_encode(call_user_func_array('str_replace', $args)), " ", r3ids(), "\n";
$args = [new Clearer("string"), ['k' => new R3Item("pair")]];
echo call_user_func_array('strtr', $args), " ", r3ids(), "\n";
$args = [['/k/', '/b/'], [new R3Item("replacement"), 'B'], new Clearer("subject")];
echo call_user_func_array('preg_replace', $args), " ", r3ids(), "\n";
$args = [new R3Pattern, [new R3Item("grep"), 'k', 'b']];
echo json_encode(call_user_func_array('preg_grep', $args)), " ", r3ids(), "\n";
$args = ['/k/', [new Clearer("grep element"), new R3Item("grep other"), 'b']];
echo json_encode(call_user_func_array('preg_grep', $args)), " ", r3ids(), "\n";
$args = [',', [new Clearer("implode"), new R3Item("second"), new R3Item("third")]];
echo call_user_func_array('implode', $args), " ", r3ids(), "\n";
$args = [new Clearer("separator"), [new R3Item("piece"), 'p']];
echo call_user_func_array('implode', $args), " ", r3ids(), "\n";
$args = [['/k/' => fn($m) => 'K', '/b/' => fn($m) => 'B'], new Clearer("subject")];
echo call_user_func_array('preg_replace_callback_array', $args), " ", r3ids(), "\n";
$args = [['/k/' => fn($m) => 'K'], [new Clearer("element"), new R3Item("other element")]];
echo json_encode(call_user_func_array('preg_replace_callback_array', $args)), " ", r3ids(), "\n";
// a user function's parameter coercion lets the object go there, the other arguments go at the call's end
function r3param(string $a, $b, $c) { echo "in r3param "; return "$a|" . $b->name . "|" . $c->name; }
$args = [new Clearer("param"), new R3Item("b"), new R3Item("c")];
echo call_user_func_array('r3param', $args), " ", r3ids(), "\n";

echo "-- a count whose old value's destructor throws discards the result\n";
class R3Count { function __destruct() { throw new Exception("count destructor"); } }
foreach (['str_replace', 'preg_replace', 'preg_replace_callback', 'preg_replace_callback_array'] as $name) {
    $count = new R3Count;
    try {
        if ($name == 'str_replace') $r = str_replace('a', 'b', ['a', 'xa'], $count);
        elseif ($name == 'preg_replace') $r = preg_replace('/a/', 'b', ['a', 'xa'], -1, $count);
        elseif ($name == 'preg_replace_callback') $r = preg_replace_callback('/a/', fn($m) => 'b', ['a', 'xa'], -1, $count);
        else $r = preg_replace_callback_array(['/a/' => fn($m) => 'b'], ['a', 'xa'], -1, $count);
        echo "$name: no throw\n";
    } catch (Exception $e) { echo "$name: ", $e->getMessage(), " count=", var_export($count, true), " result ", isset($r) ? 'set' : 'unset', "\n"; }
    unset($r, $count, $e);
}

// ---- the request's shutdown with a buffer open: destructors first (their output goes into the buffer, the
// handler's own object's too), then the handler, which still sees the globals and statics; an object it frees is
// destructed, one it leaves in a static never is

class Config { public static $mode = 'static value'; public static $kept; public static $temporary = 'alive'; }
class Temporary { function __destruct() { Config::$temporary = 'destructed'; } }
class Closer {
    public $name; function __construct($name) { $this->name = $name; } function __destruct() { echo "[destruct {$this->name}]"; }
    function finish($buffer) {
        global $site;
        Config::$kept = new Logged("kept by the handler");
        new Temporary();
        return "{" . $buffer . "|" . $site . "|" . Config::$mode . "|" . Config::$temporary . "}\n";
    }
}
$site = 'global value';
$owner = new Logged("global owner");
ob_start([new Closer("closer"), 'finish']);
echo "shutdown body ";
