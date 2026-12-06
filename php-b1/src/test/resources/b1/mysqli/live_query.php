<?php
// ext/mysqli against a live MariaDB (gate2-mariadb; a TEMPORARY table only): connecting, charsets, escaping, inserts
// and selects of NULLs, integers, floats, decimals, binary and UTF-8 strings, every fetch mode, row and field counts,
// insert ids, affected rows, result metadata, unbuffered and multiple results, errors under each report mode,
// transactions and closing. Nothing server-specific (versions, thread ids, host names) is printed.
mysqli_report(MYSQLI_REPORT_OFF);
$db = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);
var_dump($db instanceof mysqli, mysqli_connect_errno(), mysqli_connect_error());
var_dump(mysqli_get_proto_info($db), mysqli_get_server_version($db) > 100000, is_string(mysqli_get_server_info($db)));
var_dump(mysqli_thread_id($db) > 0, $db->protocol_version, $db->errno, $db->error, $db->sqlstate);
var_dump(mysqli_character_set_name($db), mysqli_set_charset($db, 'latin1'), mysqli_character_set_name($db));
var_dump(mysqli_set_charset($db, 'nonsense'), mysqli_errno($db), mysqli_error($db));
var_dump(mysqli_set_charset($db, 'utf8mb4'), $db->errno, mysqli_select_db($db, 'wordpress'));

echo "-- escaping\n";
$raw = "O'Reilly \"quoted\" back\\slash nul\0 nl\n cr\r ctrl-z\x1a zażółć";
$escaped = mysqli_real_escape_string($db, $raw);
var_dump($escaped, mysqli_escape_string($db, "it's"), bin2hex(mysqli_real_escape_string($db, "\xff\x00'")));
// NO_BACKSLASH_ESCAPES (this session's sql_mode only): quotes are doubled, nothing else is escaped
var_dump(mysqli_query($db, "SET @saved_mode = @@SESSION.sql_mode, SESSION sql_mode = 'NO_BACKSLASH_ESCAPES'"));
var_dump(mysqli_real_escape_string($db, "it's a \\ back\"slash\n"));
var_dump(mysqli_fetch_row(mysqli_query($db, "SELECT '" . mysqli_real_escape_string($db, "a'b\\c") . "'")));
var_dump(mysqli_query($db, "SET SESSION sql_mode = @saved_mode"), mysqli_real_escape_string($db, "it's \\"));

echo "-- a temporary table\n";
var_dump(mysqli_query($db, "CREATE TEMPORARY TABLE t (id INT AUTO_INCREMENT PRIMARY KEY, i BIGINT, f DOUBLE,
    d DECIMAL(10,3), s VARCHAR(60), b VARBINARY(16), u BIGINT UNSIGNED, bits BIT(8), dt DATETIME(2), n INT NULL)
    ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"));
var_dump(mysqli_affected_rows($db), mysqli_field_count($db), mysqli_warning_count($db));
var_dump(mysqli_query($db, "INSERT INTO t (i, f, d, s, b, u, bits, dt, n) VALUES
    (-9223372036854775808, 1.5, 12.345, 'zażółć gęślą jaźń 😀', X'00FF7F27', 18446744073709551615, b'101',
     '2024-02-29 12:34:56.78', NULL),
    (42, -0.1, -0.5, '$escaped', '', 0, b'0', '1999-12-31 23:59:59', 7),
    (NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL, NULL)"));
var_dump(mysqli_affected_rows($db), mysqli_insert_id($db), $db->insert_id, $db->affected_rows, mysqli_info($db));
var_dump(mysqli_query($db, "UPDATE t SET n = 8 WHERE n = 7"), mysqli_affected_rows($db), mysqli_info($db));
var_dump(mysqli_query($db, "UPDATE t SET n = 8 WHERE n = 8"), mysqli_affected_rows($db));
var_dump(mysqli_query($db, "INSERT INTO t (id) VALUES (100)"), mysqli_insert_id($db));
var_dump(mysqli_query($db, "DELETE FROM t WHERE id = 100"), mysqli_affected_rows($db), mysqli_insert_id($db));

echo "-- fetch modes\n";
$r = mysqli_query($db, "SELECT id, i, f, d, s, b, u, bits, dt, n FROM t ORDER BY id");
var_dump($r instanceof mysqli_result, mysqli_num_rows($r), mysqli_num_fields($r), mysqli_field_count($db));
var_dump($r->num_rows, $r->field_count, $r->current_field, $r->type === MYSQLI_STORE_RESULT, $db->field_count);
$row = mysqli_fetch_assoc($r);
var_dump($row, bin2hex($row['b']), $row['s'] === 'zażółć gęślą jaźń 😀', mysqli_fetch_lengths($r));
var_dump(mysqli_fetch_row($r)[4] === $raw);
var_dump(mysqli_fetch_array($r), mysqli_fetch_array($r), mysqli_fetch_row($r), mysqli_fetch_assoc($r));
var_dump(mysqli_data_seek($r, 1), mysqli_fetch_array($r, MYSQLI_NUM)[0], mysqli_data_seek($r, 9));
mysqli_data_seek($r, 0);
$object = mysqli_fetch_object($r);
var_dump($object instanceof stdClass, get_object_vars($object));
mysqli_data_seek($r, 0);
var_dump(mysqli_fetch_column($r, 1), mysqli_fetch_column($r));
mysqli_data_seek($r, 0);
var_dump(count(mysqli_fetch_all($r, MYSQLI_ASSOC)), mysqli_fetch_all($r));
mysqli_data_seek($r, 2);
var_dump(mysqli_fetch_all($r, MYSQLI_BOTH));
try {
    mysqli_fetch_array($r, 7);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_fetch_column($r, 10);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}

echo "-- metadata\n";
foreach (mysqli_fetch_fields($r) as $field) {
    echo $field->name, ' ', $field->orgname, ' ', $field->table, ' ', $field->orgtable, ' ', $field->db, ' type=',
        $field->type, ' length=', $field->length, ' charsetnr=', $field->charsetnr, ' flags=', $field->flags,
        ' decimals=', $field->decimals, ' max_length=', $field->max_length, "\n";
}
var_dump(get_object_vars(mysqli_fetch_field_direct($r, 3)));
var_dump(mysqli_field_tell($r), mysqli_fetch_field($r)->name, mysqli_fetch_field($r)->name, mysqli_field_tell($r));
var_dump(mysqli_field_seek($r, 9), mysqli_fetch_field($r)->name, mysqli_fetch_field($r), $r->current_field);
try {
    mysqli_field_seek($r, 10);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
mysqli_free_result($r);
try {
    mysqli_num_rows($r);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
$r = mysqli_query($db, "SELECT 1 AS a, 2 AS a, 'x' AS b");
var_dump(mysqli_fetch_array($r));

echo "-- native ints and floats\n";
$native = mysqli_init();
var_dump(mysqli_options($native, MYSQLI_OPT_INT_AND_FLOAT_NATIVE, 1));
var_dump(mysqli_real_connect($native, '@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307));
var_dump(mysqli_fetch_assoc(mysqli_query($native, "SELECT 1 AS i, -5 AS neg, 2.5e0 AS f, 1.25 AS d, NULL AS n,
    CAST(18446744073709551615 AS UNSIGNED) AS big, CAST(42 AS UNSIGNED) AS small, 'text' AS s")));
mysqli_close($native);

echo "-- unbuffered\n";
$u = mysqli_query($db, "SELECT id FROM t ORDER BY id", MYSQLI_USE_RESULT);
var_dump($u->type === MYSQLI_USE_RESULT, mysqli_fetch_row($u), $u->num_rows);
var_dump(mysqli_query($db, "SELECT 1"), mysqli_errno($db), mysqli_error($db));
try {
    mysqli_num_rows($u);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_data_seek($u, 0);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_fetch_row($u), mysqli_fetch_row($u), mysqli_fetch_row($u), mysqli_num_rows($u));
mysqli_free_result($u);
var_dump(mysqli_fetch_row(mysqli_query($db, "SELECT 'after'")));

echo "-- real_query and multiple results\n";
var_dump(mysqli_real_query($db, "SELECT 'stored'"), mysqli_field_count($db));
var_dump(mysqli_fetch_row(mysqli_store_result($db)));
var_dump(mysqli_multi_query($db, "SELECT 1; DO 2; SELECT 'three' AS c; UPDATE t SET n = 9 WHERE n = 8"));
do {
    $part = mysqli_store_result($db);
    var_dump($part === false ? mysqli_affected_rows($db) : mysqli_fetch_all($part));
    $more = mysqli_more_results($db);
    var_dump($more);
} while ($more && mysqli_next_result($db));
var_dump(mysqli_next_result($db), mysqli_multi_query($db, "SELECT 1; SELEC 2; SELECT 3"));
var_dump(mysqli_fetch_row(mysqli_store_result($db)), mysqli_more_results($db), mysqli_next_result($db));
var_dump(mysqli_errno($db), mysqli_more_results($db));
var_dump(mysqli_fetch_row(mysqli_query($db, "SELECT 'in sync'")));

echo "-- errors, MYSQLI_REPORT_OFF\n";
var_dump(mysqli_query($db, "SELEC 1"), mysqli_errno($db), mysqli_error($db), mysqli_sqlstate($db));
var_dump(mysqli_error_list($db), $db->errno, $db->sqlstate, count($db->error_list));
var_dump(mysqli_query($db, "SELECT 1") instanceof mysqli_result, mysqli_errno($db), mysqli_sqlstate($db));
var_dump(mysqli_error_list($db));
var_dump(mysqli_query($db, "INSERT INTO t (id) VALUES (1)"), mysqli_errno($db), mysqli_sqlstate($db));
var_dump(mysqli_query($db, "SELECT * FROM no_such_table_here"), mysqli_errno($db), mysqli_error($db));

echo "-- errors, MYSQLI_REPORT_ERROR\n";
mysqli_report(MYSQLI_REPORT_ERROR);
var_dump(mysqli_query($db, "SELEC 2"));
var_dump(mysqli_real_query($db, "SELEC 3"), mysqli_select_db($db, 'no_such_database_here'));

echo "-- errors, MYSQLI_REPORT_STRICT\n";
mysqli_report(MYSQLI_REPORT_ERROR | MYSQLI_REPORT_STRICT);
try {
    mysqli_query($db, "SELEC 4");
} catch (mysqli_sql_exception $e) {
    echo "mysqli_sql_exception: ", $e->getMessage(), "\n";
    var_dump($e->getCode(), $e->getSqlState(), $e->getLine(), mysqli_errno($db));
}
try {
    mysqli_query($db, "INSERT INTO t (id) VALUES (2)");
} catch (mysqli_sql_exception $e) {
    echo "mysqli_sql_exception: ", $e->getMessage(), " / ", $e->getCode(), " / ", $e->getSqlState(), "\n";
}
try {
    mysqli_query($db, "SELECT 1", 99);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_query($db, "SELECT 1") instanceof mysqli_result);
mysqli_report(MYSQLI_REPORT_OFF);

echo "-- transactions\n";
function rows($db) {
    return mysqli_fetch_row(mysqli_query($db, "SELECT COUNT(*) FROM t"))[0];
}
var_dump(rows($db), mysqli_autocommit($db, false), mysqli_fetch_row(mysqli_query($db, "SELECT @@autocommit")));
var_dump(mysqli_query($db, "INSERT INTO t (s) VALUES ('rolled back')"), rows($db), mysqli_rollback($db), rows($db));
var_dump(mysqli_begin_transaction($db), mysqli_query($db, "INSERT INTO t (s) VALUES ('kept')"), mysqli_commit($db));
var_dump(rows($db), mysqli_begin_transaction($db, MYSQLI_TRANS_START_READ_ONLY));
var_dump(mysqli_query($db, "INSERT INTO t (s) VALUES ('read only')"), mysqli_errno($db), mysqli_rollback($db));
var_dump(mysqli_begin_transaction($db, MYSQLI_TRANS_START_WITH_CONSISTENT_SNAPSHOT | MYSQLI_TRANS_START_READ_WRITE));
var_dump(mysqli_savepoint($db, 'sp1'), mysqli_query($db, "INSERT INTO t (s) VALUES ('to savepoint')"), rows($db));
var_dump(mysqli_query($db, "ROLLBACK TO SAVEPOINT sp1"), rows($db), mysqli_release_savepoint($db, 'sp1'));
var_dump(mysqli_commit($db), mysqli_autocommit($db, true), mysqli_fetch_row(mysqli_query($db, "SELECT @@autocommit")));
try {
    mysqli_begin_transaction($db, -1);
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_savepoint($db, '');
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}

echo "-- PHP code inside a call\n";
// the query's __toString closes the link it runs on: the link is checked after the arguments are parsed
class Closer {
    public $link;
    function __toString(): string {
        mysqli_close($this->link);
        return "SELECT 1";
    }
}
$closer = new Closer();
$closer->link = mysqli_connect('@DB_HOST@', 'wp', '@DB_PASSWORD@', 'wordpress', 3307);
try {
    mysqli_query($closer->link, $closer);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
$closer = null;

echo "-- close\n";
var_dump(mysqli_ping($db), mysqli_close($db));
try {
    mysqli_query($db, "SELECT 1");
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
echo "done\n";
