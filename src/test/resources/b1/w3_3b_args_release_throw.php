<?php
// A destructor that throws when a conversion releases a builtin's argument: its exception is pending as
// EG(exception) is in php-src. The builtin goes on (its warnings print) but runs no PHP code (a later __toString,
// a callback), drops its argument errors, chains a later throw onto it, and the call ends with it.
class D { public $s; public $n; function __construct($s = "D2", $n = "d") { $this->s = $s; $this->n = $n; }
          function __toString(): string { echo "D::toString\n"; return $this->s; }
          function __destruct() { echo "D::destruct\n"; throw new Exception($this->n); } }
class B { public $s; function __construct($s = "2y") { $this->s = $s; }
          function __toString(): string { echo "B::toString\n"; return $this->s; } }
function cls($e) { if ($e instanceof ValueError) return "ValueError"; if ($e instanceof TypeError) return "TypeError";
                   if ($e instanceof Error) return "Error"; return "Exception"; }
function show($e) { $out = []; for (; $e; $e = $e->getPrevious()) $out[] = cls($e) . "(" . $e->getMessage() . ")";
                    echo "caught: ", implode(" <- ", $out), "\n"; }
function t($label, $f) { echo "-- $label\n"; try { $f(); echo "returned\n"; } catch (Throwable $e) { show($e); } }
t("a later object is not converted", function () { return strcmp(new D, new B); });
t("a later string still is", function () { return strcmp(new D, "x"); });
t("argument error dropped", function () { return str_repeat(new D, -1); });
t("argument error dropped (str_pad)", function () { return str_pad(new D, 5, ""); });
t("str_pad: no __toString after", function () { return str_pad(new D, 5, new B); });
t("explode: argument error dropped", function () { return explode(new D(""), "a,b"); });
t("htmlspecialchars", function () { return htmlspecialchars(new D, ENT_QUOTES, new B); });
t("a warning still prints", function () { return hex2bin(new D("abc")); });
t("unserialize skips its warning", function () { return unserialize(new D("x")); });
t("str_split", function () { return str_split(new D, 0); });
t("date", function () { return date(new D("Y"), "x"); });
t("no callback runs", function () { return preg_replace_callback(new D("/x/"), function ($m) { echo "callback\n"; return "y"; }, "x"); });
t("dynamic call", function () { $f = 'str_repeat'; return $f(new D, -1); });
t("call_user_func_array", function () { return call_user_func_array('str_repeat', [new D, -1]); });
t("call_user_func_array with names", function () { return call_user_func_array('strcmp', ['string2' => new B, 'string1' => new D]); });
t("call_user_func_array over a variable", function () { $args = [new D, "x"]; $r = call_user_func_array('strcmp', $args); echo "call done\n"; return $r; });
t("frameless: after the call", function () { return str_contains(new D, new B); });
t("pack A*N, temporary", function () { return pack("A*N", new D("x")); });
t("pack A*N, variable", function () { $a = new D("x"); return pack("A*N", $a); });
t("pack A*A*", function () { return pack("A*A*", new D("x"), new stdClass); });
// an output handler is not called while the destructor's throw is pending: disabled, the bytes pass on as they are
$seen = 0;
function h($b, $mode) { global $seen; $seen++; return strtoupper($b); }
ob_start('h', 1);
echo "before\n";
try { $r = hex2bin(new D("abc")); echo "returned\n"; } catch (Exception $e) { echo "caught ", $e->getMessage(), "\n"; }
echo "after\n";
ob_end_flush();
echo "seen $seen\n";
echo "end\n";
