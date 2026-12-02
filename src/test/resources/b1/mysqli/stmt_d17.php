<?php
// mysqli statements when a bound variable's destructor throws (W3-3b Slice 3): closing gives up both bindings,
// rebinding keeps the new one, fetching assigns every column; a ValueError and the strict report chain; a
// savepoint's name ends at its first NUL byte; mysqli_fetch_all() raises an error met after some rows.
class D {
    public $name;
    public $throws;
    public function __construct($name, $throws = false) { $this->name = $name; $this->throws = $throws; }
    public function __destruct() {
        echo "[{$this->name} destructed]\n";
        if ($this->throws) {
            throw new Exception("{$this->name} threw");
        }
    }
    public function __toString(): string { return $this->name; }
}
mysqli_report(MYSQLI_REPORT_OFF);
$db = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);

echo "-- close: both bindings go\n";
$s = mysqli_prepare($db, 'SELECT ?');
$p = new D('param', true);
$r = new D('result');
var_dump(mysqli_stmt_bind_param($s, 's', $p), mysqli_stmt_bind_result($s, $r));
unset($p, $r);
try {
    mysqli_stmt_close($s);
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
echo "after close\n";

echo "-- rebinding keeps the new binding\n";
$s = mysqli_prepare($db, 'SELECT ?');
$old = new D('old', true);
var_dump(mysqli_stmt_bind_param($s, 's', $old));
unset($old);
$new = 'new value';
try {
    mysqli_stmt_bind_param($s, 's', $new);
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_execute($s), mysqli_stmt_bind_result($s, $out), mysqli_stmt_fetch($s), $out);
$x = new D('result old', true);
try {
    mysqli_stmt_bind_result($s, $x);
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
mysqli_stmt_close($s);
echo "unset x\n";
try {
    unset($x, $s);
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}

echo "-- fetch assigns every column\n";
$s = mysqli_prepare($db, "SELECT 'one', 'two'");
var_dump(mysqli_stmt_execute($s));
$a = new D('a', true);
$b = new D('b');
var_dump(mysqli_stmt_bind_result($s, $a, $b));
try {
    mysqli_stmt_fetch($s);
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
var_dump($a, $b);
mysqli_stmt_close($s);
unset($s);

echo "-- ValueError and the strict report\n";
$s = mysqli_prepare($db, 'SELECT ?');
var_dump(mysqli_stmt_send_long_data($s, 5, 'x'), mysqli_stmt_errno($s));
mysqli_report(MYSQLI_REPORT_ERROR | MYSQLI_REPORT_STRICT);
$v = 1;
try {
    mysqli_stmt_bind_param($s, 'x', $v);
} catch (Throwable $e) {
    echo $e instanceof mysqli_sql_exception ? 'mysqli_sql_exception' : 'other', ': ', $e->getMessage(), "\n";
    $previous = $e->getPrevious();
    echo 'previous: ', $previous instanceof ValueError ? 'ValueError: ' . $previous->getMessage() : 'none', "\n";
}
mysqli_report(MYSQLI_REPORT_OFF);
unset($s, $e, $previous);

echo "-- savepoint names end at NUL\n";
var_dump(mysqli_begin_transaction($db));
var_dump(mysqli_savepoint($db, "sp\0junk"));
var_dump(mysqli_query($db, 'ROLLBACK TO SAVEPOINT sp'), mysqli_errno($db));
var_dump(mysqli_release_savepoint($db, "sp\0more"), mysqli_errno($db));
var_dump(mysqli_rollback($db));
echo "-- mysqli_fetch_all with an error after some rows\n";
mysqli_report(MYSQLI_REPORT_ERROR | MYSQLI_REPORT_STRICT);
$r = mysqli_query($db, 'SELECT IF(seq = 3, (SELECT 1 UNION SELECT 2), seq) FROM seq_1_to_5', MYSQLI_USE_RESULT);
try {
    var_dump(mysqli_fetch_all($r));
} catch (mysqli_sql_exception $e) {
    echo 'caught: ', $e->getCode(), ' ', $e->getMessage(), "\n";
}
mysqli_report(MYSQLI_REPORT_OFF);
var_dump(mysqli_fetch_row(mysqli_query($db, 'SELECT 1')));
echo "done\n";
