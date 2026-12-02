<?php
// mysqli objects freed without being closed (W3-3b Round 2 sign-off): a statement dropped at a function's end or
// unset closes on the server and gives up its bound variables (their destructors run then, a bound array element
// is no longer a reference), an unbuffered result is read off the wire, a link's connection closes; the next
// command on the connection works.
class A { public $name; function __construct($name) { $this->name = $name; }
          function __destruct() { echo "[{$this->name} destructed]\n"; }
          function __toString(): string { return $this->name; } }
class T { public $name; function __construct($name) { $this->name = $name; }
          function __destruct() { echo "[{$this->name} destructed]\n"; throw new Exception("{$this->name} threw"); }
          function __toString(): string { return $this->name; } }
function show($e) { $out = []; for (; $e; $e = $e->getPrevious()) $out[] = $e->getMessage(); echo "caught: ", implode(" <- ", $out), "\n"; }
mysqli_report(MYSQLI_REPORT_OFF);
$db = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);

echo "-- fetch one row, return without closing, twice\n";
function one($db, $id) { $s = mysqli_prepare($db, 'SELECT ?'); if ($s === false) { echo "prepare failed: ", mysqli_errno($db), " ", mysqli_error($db), "\n"; return null; }
    mysqli_stmt_bind_param($s, 's', $id); mysqli_stmt_execute($s); mysqli_stmt_bind_result($s, $v); mysqli_stmt_fetch($s); return $v; }
var_dump(one($db, 'first'));
var_dump(one($db, 'second'));
var_dump(mysqli_errno($db));

echo "-- unbuffered result dropped without mysqli_free_result\n";
$r = mysqli_query($db, 'SELECT 1 UNION SELECT 2', MYSQLI_USE_RESULT);
var_dump(mysqli_fetch_row($r));
unset($r);
$q = mysqli_query($db, 'SELECT 3');
var_dump($q === false ? mysqli_error($db) : mysqli_fetch_row($q));
function first_of($db) { $r = mysqli_query($db, 'SELECT 4 UNION SELECT 5 UNION SELECT 6', MYSQLI_USE_RESULT); return mysqli_fetch_row($r)[0]; }
var_dump(first_of($db), first_of($db));

echo "-- array elements bound, statement closed\n";
$a = ['x', 'y'];
$s = mysqli_prepare($db, 'SELECT ?, ?');
mysqli_stmt_bind_param($s, 'ss', $a[0], $a[1]);
mysqli_stmt_close($s);
$b = $a; $b[0] = 'changed'; var_dump($a[0]);
unset($s, $a, $b);

echo "-- array elements bound, statement unset (never closed, never executed)\n";
$a = ['x', 'y'];
$s = mysqli_prepare($db, 'SELECT ?, ?');
mysqli_stmt_bind_param($s, 'ss', $a[0], $a[1]);
unset($s);
var_dump($a);
$b = $a; $b[0] = 'changed'; var_dump($a[0]);
unset($a, $b);

echo "-- an INSERT helper that returns its parameters\n";
mysqli_query($db, 'CREATE TEMPORARY TABLE leak_t (a VARCHAR(10), b VARCHAR(10))');
function insert($db, array $params) {
    $s = mysqli_prepare($db, 'INSERT INTO leak_t VALUES (?, ?)');
    mysqli_stmt_bind_param($s, 'ss', $params[0], $params[1]);
    mysqli_stmt_execute($s);
    return $params;
}
$row = insert($db, ['p', 'q']);
$copy = $row; $copy[0] = 'changed';
var_dump($row[0]);
var_dump(mysqli_fetch_all(mysqli_query($db, 'SELECT * FROM leak_t')));

echo "-- unset while bound, then closed\n";
$s = mysqli_prepare($db, 'SELECT ?');
$p = new A('param'); $r = new A('result');
mysqli_stmt_bind_param($s, 's', $p); mysqli_stmt_bind_result($s, $r);
echo "before unset\n"; unset($p, $r); echo "after unset\n";
mysqli_stmt_close($s); echo "after close\n";
unset($s);

echo "-- statement dropped at function exit, never closed\n";
function f($db) { $s = mysqli_prepare($db, 'SELECT ?'); $p = new A('f-param'); mysqli_stmt_bind_param($s, 's', $p); echo "f ends\n"; }
f($db); echo "after f\n";

echo "-- statement unset, never closed, variables unset first\n";
$s = mysqli_prepare($db, 'SELECT ?');
$p = new A('u-param'); $r = new A('u-result');
mysqli_stmt_bind_param($s, 's', $p); mysqli_stmt_bind_result($s, $r);
unset($p, $r); echo "variables unset\n";
unset($s); echo "statement unset\n";

echo "-- statement unset first, then the variables\n";
$s = mysqli_prepare($db, 'SELECT ?');
$p = new A('v-param'); $r = new A('v-result');
mysqli_stmt_bind_param($s, 's', $p); mysqli_stmt_bind_result($s, $r);
unset($s); echo "statement unset\n";
unset($p); echo "p unset\n"; unset($r); echo "r unset\n";

echo "-- statement variable overwritten by a new statement\n";
$s = mysqli_prepare($db, 'SELECT ?');
$p = new A('o-param');
mysqli_stmt_bind_param($s, 's', $p);
unset($p); echo "p unset\n";
$s = mysqli_prepare($db, 'SELECT 1'); echo "s overwritten\n";
mysqli_stmt_close($s);

echo "-- execute, fetch, dropped in a function\n";
function g($db, $v) { $s = mysqli_prepare($db, 'SELECT ?'); mysqli_stmt_bind_param($s, 's', $v); mysqli_stmt_execute($s);
    $o = new A('g-out'); mysqli_stmt_bind_result($s, $o); var_dump(mysqli_stmt_fetch($s), $o); echo "g ends\n"; }
g($db, new A('g-in')); echo "after g\n";

echo "-- a throwing binding given up when the statement is unset\n";
$s = mysqli_prepare($db, 'SELECT ?');
$t = new T('t-param');
mysqli_stmt_bind_param($s, 's', $t);
unset($t);
try { unset($s); echo "not reached\n"; } catch (Exception $e) { show($e); }
var_dump(mysqli_fetch_row(mysqli_query($db, 'SELECT 7')));

echo "-- throwing bindings given up at a function's end\n";
function h($db) { $s = mysqli_prepare($db, 'SELECT ?'); $p = new T('h-param'); $r = new T('h-result');
    mysqli_stmt_bind_param($s, 's', $p); mysqli_stmt_bind_result($s, $r); unset($p, $r); echo "h ends\n"; }
try { h($db); echo "not reached\n"; } catch (Exception $e) { show($e); }
var_dump(mysqli_fetch_row(mysqli_query($db, 'SELECT 8')));

echo "-- a link freed without mysqli_close\n";
function link_id() { $l = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307); return mysqli_thread_id($l); }
$id = link_id();
for ($i = 0; $i < 100; $i++) {
    $n = mysqli_fetch_row(mysqli_query($db, "SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE ID = $id"))[0];
    if ($n == 0) break;
    usleep(20000);
}
var_dump($n);

echo "-- left bound at the script's end\n";
$s = mysqli_prepare($db, 'SELECT ?');
$p = new A('end-param');
mysqli_stmt_bind_param($s, 's', $p);
unset($p);
echo "end\n";
