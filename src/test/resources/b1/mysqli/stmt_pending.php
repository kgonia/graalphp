<?php
// mysqli statements go on when a bound variable's destructor throws (W3-3b Slice 3 re-review): preparing again
// prepares the new statement, executing with a list of values binds and runs it, freeing the result goes back to
// PREPARED, and closing refreshes the connection's error; each raises the destructor's exception at the end.
class D {
    public $name;
    public function __construct($name) { $this->name = $name; }
    public function __destruct() {
        echo "[{$this->name} destructed]\n";
        throw new Exception("{$this->name} threw");
    }
    public function __toString(): string { return $this->name; }
}
mysqli_report(MYSQLI_REPORT_OFF);
$db = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);

echo "-- prepare again\n";
$s = mysqli_stmt_init($db);
var_dump(mysqli_stmt_prepare($s, 'SELECT ?'));
$p = new D('prepared param');
var_dump(mysqli_stmt_bind_param($s, 's', $p));
unset($p);
try {
    var_dump(mysqli_stmt_prepare($s, 'SELECT 42'));
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_execute($s), mysqli_stmt_errno($s), mysqli_stmt_error($s), mysqli_stmt_param_count($s));
$v = null;
mysqli_stmt_bind_result($s, $v);
var_dump(mysqli_stmt_fetch($s), $v);
mysqli_stmt_close($s);

echo "-- execute with a list of values\n";
mysqli_query($db, 'CREATE TEMPORARY TABLE pending_t (v VARCHAR(20))');
$s = mysqli_prepare($db, 'INSERT INTO pending_t VALUES (?)');
$p = new D('old param');
var_dump(mysqli_stmt_bind_param($s, 's', $p));
unset($p);
try {
    var_dump(mysqli_stmt_execute($s, ['new']));
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_affected_rows($s), mysqli_stmt_errno($s));
var_dump(mysqli_fetch_all(mysqli_query($db, 'SELECT v FROM pending_t')));
var_dump(mysqli_stmt_execute($s, ['again']), mysqli_stmt_affected_rows($s));
mysqli_stmt_close($s);

echo "-- free_result\n";
$s = mysqli_prepare($db, 'SELECT 1 UNION SELECT 2');
$r = new D('result');
var_dump(mysqli_stmt_bind_result($s, $r), mysqli_stmt_execute($s), mysqli_stmt_store_result($s));
unset($r);
try {
    mysqli_stmt_free_result($s);
    echo "freed\n";
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_num_rows($s), mysqli_stmt_execute($s), mysqli_stmt_errno($s));
$x = null;
mysqli_stmt_bind_result($s, $x);
var_dump(mysqli_stmt_fetch($s), $x);
mysqli_stmt_close($s);

echo "-- close after an error\n";
$s = mysqli_prepare($db, 'SELECT ?');
$p = new D('closed param');
mysqli_stmt_bind_param($s, 's', $p);
unset($p);
var_dump(mysqli_query($db, 'SELEC 1'), $db->errno, $db->error);
try {
    mysqli_stmt_close($s);
} catch (Exception $e) {
    echo 'caught: ', $e->getMessage(), "\n";
}
var_dump($db->errno, $db->error);
mysqli_close($db);
echo "done\n";
