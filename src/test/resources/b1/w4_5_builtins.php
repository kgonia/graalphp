<?php
class Binding {
    private $secret = 42;
    public function trace($v) { return debug_backtrace(DEBUG_BACKTRACE_PROVIDE_OBJECT, 1); }
}
class_alias(Binding::class, 'OtherBinding');
$o = new OtherBinding;
$extra = 1;
$f = function () use ($extra) { return $this->secret + $extra; };
var_dump(Closure::bind($f, $o, Binding::class)(), $f->bindTo($o, Binding::class)(), Closure::fromCallable('strlen')('abc'));
$row = $o->trace(4)[0];
echo json_encode([basename($row['file']), $row['line'], $row['class'], $row['type'], $row['function'], $row['object'] === $o, $row['args']]), "\n";
function noArgs($arg) { return debug_backtrace(DEBUG_BACKTRACE_IGNORE_ARGS, 1); }
var_dump(isset(noArgs(2)[0]['args']));
var_dump(json_validate('{"a":1}'), json_validate('[}'), json_last_error());
$id = session_create_id('pre-');
var_dump(strlen($id), substr($id, 0, 4), $id !== session_create_id('pre-'));
var_dump(LOG_USER, LOG_ALERT, LOG_LOCAL7, LOG_PERROR);
$i = 0;
ini_set('zend.assertions', '0');
assert(++$i, "skipped");
ini_set('zend.assertions', '1');
try { assert(false, "enabled"); } catch (AssertionError $e) { echo $e->getMessage(), "\n"; }
var_dump($i);
