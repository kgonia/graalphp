<?php
class P { function f($a, &$b) { $b = 5; return 1; } function g($x) { return $x; }
  function run() { $l = []; $this->f(1, $l[]); var_dump($l); $m = []; try { $this->g($m[]); } catch (Error $e) { echo $e->getMessage(), "\n"; } } }
(new P)->run();
function h(&$r) { $r = 'h'; }
$q = []; h($q[]); h($q['k'][]); var_dump($q);
class S2 { public $data = []; public $datas = []; public $ns = ['a']; public $el = ['b'];
  function open() { $this->datas[] = &$this->data; $this->data = &$this->data['child'][end($this->ns)][end($this->el)][]; $this->data = ['x' => 1]; }
}
$s = new S2; $s->open(); $s->open(); var_dump($s->datas[0]);
$a = []; $r = &$a[]; $r = 1; $r2 = &$a['z'][]; $r2 = 2; var_dump($a);
$f="g5"; function g5($x){} $m=[]; try { $f($m[]); } catch (Error $e) { echo get_class($e),$e->getMessage(); } var_dump($m);
function gen() { $a = []; $r = &$a[]; $r = 1; yield 1; h10($a[]); yield 2; $o = new stdClass; $o->l = []; $x = &$o->l[]; $x = 'o'; var_dump($a, $o); }
function h10(&$z) { $z = 'h'; }
foreach (gen() as $v) echo $v, "\n";
$s = "ab"; try { $r = &$s[]; } catch (Error $e) { echo $e->getMessage(), "\n"; }
class Q { static $l = []; } $p = &Q::$l[]; $p = 3; var_dump(Q::$l);
$arr = [1]; try { h2($arr[]); } catch (Error $e) { echo $e->getMessage(), "\n"; } function h2($v) {}
