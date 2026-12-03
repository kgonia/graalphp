<?php
// set_error_handler/restore_error_handler keep a stack; a handler returning false leaves the error to PHP.
var_dump(set_error_handler('first_handler'));
function first_handler($no, $str, $file, $line) {
    echo "first: [$no] $str at ", basename($file), ":$line\n";
    return true;
}
echo $a;
var_dump(set_error_handler(function ($no, $str) { echo "second: $str\n"; return false; }));
echo $b;                                   // handled, then shown by PHP too
$prev = set_error_handler(null);
var_dump($prev instanceof Closure);
echo $c;                                   // no handler
restore_error_handler();
restore_error_handler();
echo $d;                                   // first_handler again
var_dump(restore_error_handler(), restore_error_handler(), restore_error_handler());
echo $e;                                   // the stack is empty: PHP shows it

// levels: only the masked levels reach the handler
set_error_handler(function ($no, $str) { echo "notice-only: $str\n"; return true; }, E_USER_NOTICE);
trigger_error('a user notice');
trigger_error('a user warning', E_USER_WARNING);
restore_error_handler();

// trigger_error and user_error with each user level
trigger_error('plain notice');
user_error('deprecated thing', E_USER_DEPRECATED);
var_dump(trigger_error('warned', E_USER_WARNING));
try { trigger_error('bad', E_WARNING); } catch (ValueError $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }

// a handler turning errors into exceptions
set_error_handler(static function (int $level, string $message, string $file, int $line): bool {
    throw new ErrorException($message, 0, $level, $file, $line);
});
try {
    $arr = [];
    echo $arr['nope'];
    echo "not reached\n";
} catch (ErrorException $ex) {
    echo 'ErrorException: ', $ex->getMessage(), ' severity ', $ex->getSeverity(), ' line ', $ex->getLine(), "\n";
}
try { echo intdiv(1, 0); } catch (DivisionByZeroError $z) { echo get_class($z), "\n"; }
restore_error_handler();

// while a handler runs it is not installed: its own errors are PHP's
set_error_handler(function ($no, $str) {
    echo "handling: $str\n";
    echo $insideHandler;
    return true;
});
echo $outer;
restore_error_handler();

// a handler that installs another one while it runs keeps the new one
set_error_handler(function ($no, $str) {
    echo "replacing on: $str\n";
    set_error_handler(function ($no, $str) { echo "replacement: $str\n"; return true; });
    return true;
});
echo $one;
echo $two;
restore_error_handler();
restore_error_handler();

// handlers are released when restored (D17): the closure's captured object is destructed then
class Probe { public function __destruct() { echo "probe destructed\n"; } }
function install() {
    $p = new Probe();
    set_error_handler(function () use ($p) { return true; });
}
install();
echo "installed\n";
restore_error_handler();
echo "restored\n";

// an object method as handler, and the handler's return value
class Collector {
    public array $seen = [];
    public function collect($no, $str) { $this->seen[] = $str; return null; }
}
$col = new Collector();
set_error_handler([$col, 'collect']);
echo $m1;
echo $m2;
restore_error_handler();
var_dump($col->seen);
echo "end\n";
