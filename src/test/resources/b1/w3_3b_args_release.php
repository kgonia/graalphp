<?php
// A builtin's object argument converted by a string parameter is released at its conversion, as php-src's frame
// does (zend_parse_arg_str_weak's OBJ_RELEASE): a temporary's destructor runs before the next argument converts. A
// variable still owns its object; a call php-src compiles frameless keeps its operands until it returns.
class A { public $s; function __construct($s = "A2") { $this->s = $s; }
          function __toString(): string { echo "A::toString\n"; return $this->s; }
          function __destruct() { echo "A::destruct\n"; } }
class B { public $s; function __construct($s = "2y") { $this->s = $s; }
          function __toString(): string { echo "B::toString\n"; return $this->s; } }
echo "-- the W3-3b Slice 2 table\n";
echo "password_verify: "; password_verify(new A("pw"), new B("2y")); echo "\n";
echo "password_hash: "; password_hash(new A("pw"), new B("2y"), ['cost' => 4]); echo "\n";
echo "password_needs_rehash: "; password_needs_rehash(new A("x"), new B("2y")); echo "\n";
echo "crypt: "; crypt(new A("pw"), new B("xx")); echo "\n";
echo "pack: "; pack(new A("A2"), new B("2y")); echo "\n";
echo "unpack: "; unpack(new A("A2"), new B("2y")); echo "\n";
echo "strip_tags: "; strip_tags(new A("<b>x</b>"), new B("<b>")); echo "\n";
echo "strip_tags array: "; strip_tags(new A("<b>x</b>"), [new B("b")]); echo "\n";
echo "sscanf: "; sscanf(new A("12"), new B("%d")); echo "\n";
echo "http_build_query: "; http_build_query([1, 2], new A("p"), new B("&")); echo "\n";
echo "date_parse_from_format: "; date_parse_from_format(new A("Y"), new B("2020")); echo "\n";
echo "-- top level (frame body)\n";
strcmp(new A, new B); echo "call done\n";
echo "-- top level, four arguments\n";
str_pad(new A, 5, new B, STR_PAD_LEFT); echo "call done\n";
function fast() { strcmp(new A, new B); echo "call done\n"; }
echo "-- function\n"; fast();
function many() { substr_count(new A, new B, 0, 1); echo "call done\n"; }
echo "-- function, four arguments\n"; many();
function gen() { yield 1; strcmp(new A, new B); echo "call done\n"; yield 2; }
echo "-- generator\n"; foreach (gen() as $v) echo "yield $v\n";
echo "-- callback after the conversion\n";
preg_replace_callback(new A("/x/"), function ($m) { echo "callback\n"; return "y"; }, "x"); echo "call done\n";
echo "-- dynamic call\n";
$f = 'strcmp'; $f(new A, new B); echo "call done\n";
echo "-- call_user_func_array over a literal\n";
call_user_func_array('strcmp', [new A, new B]); echo "call done\n";
echo "-- call_user_func_array with names\n";
call_user_func_array('strcmp', ['string2' => new B, 'string1' => new A]); echo "call done\n";
echo "-- call_user_func_array over a variable\n";
$args = [new A, new B]; call_user_func_array('strcmp', $args); echo "call done\n"; $args = null; echo "released\n";
echo "-- array_map\n";
array_map('strtoupper', [new A]); echo "call done\n";
echo "-- argument kept\n";
$kept = array_pad([], 1, new A); echo "call done\n"; $kept = null; echo "released\n";
echo "-- argument returned\n";
$back = array_fill(0, 1, new A); echo "call done\n"; $back = null; echo "released\n";
echo "-- variable argument\n";
$a = new A; strcmp($a, new B); echo "call done\n"; $a = null; echo "released\n";
echo "-- __toString clears its own variable\n";
class C { function __toString(): string { global $c; echo "C::toString\n"; $c = null; return "c"; }
          function __destruct() { echo "C::destruct\n"; } }
$c = new C; strcmp($c, new B); echo "call done\n";
echo "-- frameless site\n";
str_replace(new A, new B, "x"); echo "call done\n";
strpos(new A, new B); echo "call done\n";
echo "-- frameless name, more arguments than its frameless arity\n";
preg_match(new A("/x/"), new B, $m); echo "call done\n";
echo "-- by-reference parameter\n";
$r = sscanf(new A("12"), new B("%d"), $out); echo "call done $out\n";
echo "end\n";
