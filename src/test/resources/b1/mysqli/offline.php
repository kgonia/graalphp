<?php
// ext/mysqli without a server: the client's version, mysqli_init()'s link, refused and unresolvable connections under
// each report mode, mysqli_sql_exception, argument errors and closed objects.
var_dump(mysqli_get_client_info() === "mysqlnd " . PHP_VERSION, mysqli_get_client_version() === PHP_VERSION_ID);
var_dump(extension_loaded('mysqli'), function_exists('mysqli_stmt_bind_param'));
var_dump(MYSQLI_REPORT_OFF, MYSQLI_REPORT_ERROR, MYSQLI_REPORT_STRICT, MYSQLI_REPORT_INDEX, MYSQLI_REPORT_ALL);
var_dump(MYSQLI_ASSOC, MYSQLI_NUM, MYSQLI_BOTH, MYSQLI_STORE_RESULT, MYSQLI_USE_RESULT, MYSQLI_ASYNC);
var_dump(MYSQLI_CLIENT_FOUND_ROWS, MYSQLI_CLIENT_SSL, MYSQLI_OPT_CONNECT_TIMEOUT, MYSQLI_INIT_COMMAND);
var_dump(MYSQLI_TYPE_LONG, MYSQLI_TYPE_VAR_STRING, MYSQLI_TYPE_NEWDECIMAL, MYSQLI_NOT_NULL_FLAG, MYSQLI_PRI_KEY_FLAG);
var_dump(MYSQLI_TRANS_START_READ_ONLY, MYSQLI_TRANS_COR_AND_CHAIN, MYSQLI_OPT_INT_AND_FLOAT_NATIVE);

echo "-- mysqli_init\n";
$link = mysqli_init();
var_dump($link instanceof mysqli, mysqli_connect_errno(), mysqli_connect_error());
var_dump($link->errno, $link->error, $link->connect_errno, $link->connect_error);
var_dump($link->client_info === "mysqlnd " . PHP_VERSION, $link->client_version === PHP_VERSION_ID);
var_dump(mysqli_options($link, MYSQLI_OPT_CONNECT_TIMEOUT, 5));
var_dump(mysqli_options($link, MYSQLI_INIT_COMMAND, 'SET @a = 1'));
var_dump(mysqli_options($link, 12345, 1));
foreach (['mysqli_query', 'mysqli_real_escape_string', 'mysqli_errno', 'mysqli_stmt_init', 'mysqli_ping'] as $fn) {
    try {
        var_dump($fn === 'mysqli_query' || $fn === 'mysqli_real_escape_string' ? $fn($link, 'x') : $fn($link));
    } catch (Error $e) {
        echo $fn, ": ", $e->getMessage(), "\n";
    }
}

echo "-- refused, MYSQLI_REPORT_OFF\n";
var_dump(mysqli_report(MYSQLI_REPORT_OFF));
var_dump(mysqli_real_connect($link, '127.0.0.1', 'nobody', 'secret', 'none', 1));
var_dump(mysqli_connect_errno(), mysqli_connect_error());
var_dump($link->connect_errno, $link->connect_error, $link->errno);
var_dump(mysqli_connect('127.0.0.1', 'nobody', 'secret', 'none', 1));
var_dump(mysqli_connect_errno());

echo "-- refused, MYSQLI_REPORT_ERROR\n";
mysqli_report(MYSQLI_REPORT_ERROR);
var_dump(mysqli_connect('127.0.0.1', 'nobody', 'secret', 'none', 1));

echo "-- refused, MYSQLI_REPORT_STRICT\n";
mysqli_report(MYSQLI_REPORT_ERROR | MYSQLI_REPORT_STRICT);
try {
    mysqli_connect('127.0.0.1', 'nobody', 'secret', 'none', 1);
    echo "connected?\n";
} catch (mysqli_sql_exception $e) {
    echo "mysqli_sql_exception: ", $e->getMessage(), " / ", $e->getCode(), " / ", $e->getSqlState(), "\n";
    var_dump($e instanceof RuntimeException, $e instanceof Exception, $e instanceof Throwable, $e->getLine());
}
try {
    mysqli_real_connect($link, '127.0.0.1', 'nobody', 'secret', 'none', 1);
} catch (Exception $e) {
    echo "Exception: ", $e->getMessage(), " / ", $e->getCode(), "\n";
}
var_dump(mysqli_connect_errno(), mysqli_connect_error());

echo "-- no such host, no such socket\n";
mysqli_report(MYSQLI_REPORT_OFF);
var_dump(mysqli_connect('nonexistent.invalid', 'nobody', 'secret', 'none', 3306));
var_dump(mysqli_connect_errno(), mysqli_connect_error());
var_dump(mysqli_connect('localhost', 'nobody', 'secret', 'none', 0, '/nonexistent/mysql.sock'));
var_dump(mysqli_connect_errno(), mysqli_connect_error());

echo "-- argument errors\n";
try {
    mysqli_query('link', 'SELECT 1');
} catch (TypeError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_query($link, '');
} catch (ValueError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_fetch_assoc($link);
} catch (TypeError $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_stmt_execute(null);
} catch (TypeError $e) {
    echo $e->getMessage(), "\n";
}

echo "-- close\n";
var_dump(mysqli_close($link));
try {
    mysqli_close($link);
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
try {
    mysqli_query($link, 'SELECT 1');
} catch (Error $e) {
    echo $e->getMessage(), "\n";
}
var_dump(mysqli_connect_errno());
echo "done\n";
