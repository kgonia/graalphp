<?php
// ext/mysqli's prepared statements against a live MariaDB (gate2-mariadb; a TEMPORARY table only): prepare, bound
// parameters of each type (by reference), PHP 8.1's execute parameters, long data, bound results, get_result and
// store_result, the binary protocol's values, row counts, insert ids, the statement state machine's errors and close.
mysqli_report(MYSQLI_REPORT_OFF);
$db = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);
mysqli_query($db, "CREATE TEMPORARY TABLE p (id INT AUTO_INCREMENT PRIMARY KEY, i BIGINT, f DOUBLE, fl FLOAT,
    d DECIMAL(10,3), s VARCHAR(60), b BLOB, u BIGINT UNSIGNED, bits BIT(8), dt DATETIME(2), tm TIME(2), da DATE,
    y YEAR, ti TINYINT UNSIGNED, n INT NULL) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4");

echo "-- prepare and bind_param\n";
$insert = mysqli_prepare($db, "INSERT INTO p (i, f, d, s, b) VALUES (?, ?, ?, ?, ?)");
var_dump($insert instanceof mysqli_stmt, mysqli_stmt_param_count($insert), mysqli_stmt_field_count($insert));
var_dump($insert->param_count, $insert->field_count, $insert->errno, $insert->sqlstate, $insert->id > 0);
var_dump(mysqli_stmt_execute($insert), mysqli_stmt_errno($insert), mysqli_stmt_error($insert));
$i = 7;
$f = 2.5;
$d = '12.5';
$s = 'zażółć 😀';
$b = null;
var_dump(mysqli_stmt_bind_param($insert, 'idssb', $i, $f, $d, $s, $b));
var_dump(mysqli_stmt_send_long_data($insert, 4, "\x00\xffblob"), mysqli_stmt_send_long_data($insert, 4, "-more"));
var_dump(mysqli_stmt_execute($insert), mysqli_stmt_affected_rows($insert), mysqli_stmt_insert_id($insert));
var_dump(mysqli_insert_id($db), $insert->insert_id, $insert->affected_rows, mysqli_affected_rows($db));
$i = PHP_INT_MIN;
$f = -0.125;
$s = "it's \"quoted\"";
$d = 3;
var_dump(mysqli_stmt_execute($insert), mysqli_stmt_insert_id($insert));
$i = '123abc';
$f = '1e3';
$s = 42;
$d = null;
var_dump(mysqli_stmt_execute($insert), mysqli_stmt_insert_id($insert));
$i = null;
$f = null;
$s = null;
var_dump(mysqli_stmt_execute($insert));
var_dump(mysqli_stmt_execute($insert, [5, 0.5, '1.25', 'from execute', 'blob']), mysqli_stmt_insert_id($insert));
var_dump(mysqli_stmt_execute($insert, [null, null, null, null, null]));
try {
    mysqli_stmt_execute($insert, [1, 2]);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_stmt_execute($insert, ['a' => 1, 'b' => 2, 'c' => 3, 'd' => 4, 'e' => 5]);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_stmt_bind_param($insert, 'ii', $i, $f);
} catch (ArgumentCountError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_stmt_bind_param($insert, 'iii', $i, $f);
} catch (ArgumentCountError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_stmt_bind_param($insert, '', $i);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_stmt_bind_param($insert, 'iixss', $i, $f, $d, $s, $b);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_send_long_data($insert, 9, 'x'));
var_dump(mysqli_stmt_fetch($insert), mysqli_stmt_errno($insert), mysqli_stmt_error($insert));
var_dump(mysqli_stmt_get_result($insert), mysqli_stmt_errno($insert));
var_dump(mysqli_stmt_error_list($insert), mysqli_stmt_sqlstate($insert));
var_dump(mysqli_stmt_close($insert));
try {
    mysqli_stmt_execute($insert);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}

echo "-- the binary protocol's values\n";
var_dump(mysqli_query($db, "INSERT INTO p (i, f, fl, d, s, u, bits, dt, tm, da, y, ti) VALUES
    (1, 1.5, 1.1, 2.25, 'text', 18446744073709551615, b'101', '2024-02-29 12:34:56.78', '-01:02:03.45',
     '2024-01-02', 2024, 255)"));
$id = mysqli_insert_id($db);
$select = mysqli_prepare($db, "SELECT id, i, f, fl, d, s, b, u, bits, dt, tm, da, y, ti, n FROM p WHERE id = ?");
var_dump(mysqli_stmt_bind_param($select, 'i', $id), mysqli_stmt_execute($select), $select->field_count);
$result = mysqli_stmt_get_result($select);
var_dump($result instanceof mysqli_result, mysqli_num_rows($result), mysqli_fetch_assoc($result));
var_dump(mysqli_fetch_assoc($result));
$id = 1;
var_dump(mysqli_stmt_execute($select));
$row = mysqli_fetch_assoc(mysqli_stmt_get_result($select));
var_dump(bin2hex($row['b']), $row['s'], $row['i'], $row['f']);

echo "-- bind_result and fetch\n";
$all = mysqli_prepare($db, "SELECT id, i, s, n FROM p ORDER BY id");
var_dump(mysqli_stmt_fetch($all), mysqli_stmt_errno($all), mysqli_stmt_error($all));
try {
    mysqli_stmt_bind_result($all, $c1, $c2);
} catch (ArgumentCountError $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_errno($all), $c1);
var_dump(mysqli_stmt_execute($all), mysqli_stmt_num_rows($all), mysqli_stmt_affected_rows($all));
var_dump(mysqli_stmt_store_result($all), mysqli_stmt_num_rows($all), mysqli_stmt_affected_rows($all), $all->num_rows);
var_dump(mysqli_stmt_bind_result($all, $c1, $c2, $c3, $c4));
while (mysqli_stmt_fetch($all)) {
    var_dump([$c1, $c2, $c3, $c4]);
}
var_dump(mysqli_stmt_fetch($all));
mysqli_stmt_data_seek($all, 1);
var_dump(mysqli_stmt_fetch($all), $c1);
var_dump(mysqli_stmt_get_result($all), mysqli_stmt_errno($all), mysqli_stmt_error($all));
mysqli_stmt_free_result($all);
var_dump(mysqli_stmt_fetch($all), mysqli_stmt_errno($all));
var_dump(mysqli_stmt_result_metadata($all));
$meta = mysqli_stmt_result_metadata($select);
var_dump(mysqli_num_fields($meta), mysqli_fetch_field($meta)->name, mysqli_fetch_row($meta));
var_dump(mysqli_stmt_result_metadata(mysqli_prepare($db, "DO 1")), mysqli_stmt_execute($all));
var_dump(mysqli_fetch_field(mysqli_stmt_result_metadata($all))->name, mysqli_stmt_free_result($all));

echo "-- unbuffered statement results\n";
var_dump(mysqli_stmt_execute($all), mysqli_stmt_fetch($all), $c1);
var_dump(mysqli_query($db, "SELECT 1"), mysqli_errno($db), mysqli_error($db));
var_dump(mysqli_stmt_fetch($all), $c1, mysqli_stmt_reset($all), mysqli_stmt_fetch($all));
var_dump(mysqli_query($db, "SELECT 'in sync'") instanceof mysqli_result);
var_dump(mysqli_stmt_execute($all), mysqli_stmt_get_result($all) instanceof mysqli_result);
var_dump(mysqli_stmt_get_result($all), mysqli_stmt_errno($all), mysqli_stmt_fetch($all));

echo "-- stmt_init and errors\n";
$stmt = mysqli_stmt_init($db);
var_dump($stmt instanceof mysqli_stmt, $stmt->errno, $stmt->sqlstate);
try {
    mysqli_stmt_execute($stmt);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_prepare($stmt, "SELEC ?"), mysqli_stmt_errno($stmt), $stmt->sqlstate);
var_dump(mysqli_stmt_error($stmt), mysqli_errno($db), count(mysqli_stmt_error_list($stmt)));
try {
    mysqli_stmt_sqlstate($stmt);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_prepare($stmt, "SELECT ? + 1 AS x"), mysqli_stmt_errno($stmt));
$x = 41;
var_dump(mysqli_stmt_bind_param($stmt, 'i', $x), mysqli_stmt_execute($stmt));
var_dump(mysqli_fetch_row(mysqli_stmt_get_result($stmt)));
var_dump(mysqli_prepare($db, "SELECT * FROM no_such_table_here"), mysqli_errno($db), mysqli_error($db));
mysqli_report(MYSQLI_REPORT_ERROR);
var_dump(mysqli_prepare($db, "SELEC 1"));
mysqli_report(MYSQLI_REPORT_ERROR | MYSQLI_REPORT_STRICT);
try {
    mysqli_prepare($db, "SELEC 2");
} catch (mysqli_sql_exception $e) {
    echo "mysqli_sql_exception: ", $e->getCode(), " / ", $e->getSqlState(), "\n";
}
$dup = mysqli_prepare($db, "INSERT INTO p (id) VALUES (?)");
$one = 1;
mysqli_stmt_bind_param($dup, 'i', $one);
try {
    mysqli_stmt_execute($dup);
} catch (mysqli_sql_exception $e) {
    echo "mysqli_sql_exception: ", $e->getMessage(), " / ", $e->getCode(), " / ", $e->getSqlState(), "\n";
}
var_dump(mysqli_stmt_errno($dup), mysqli_stmt_sqlstate($dup));
mysqli_report(MYSQLI_REPORT_OFF);

echo "-- close\n";
var_dump(mysqli_stmt_close($select), mysqli_stmt_close($all), mysqli_close($db));
try {
    mysqli_stmt_fetch($all);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_stmt_execute($stmt), mysqli_stmt_errno($stmt), mysqli_stmt_error($stmt), mysqli_stmt_close($stmt));
echo "done\n";
