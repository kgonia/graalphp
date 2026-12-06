<?php
class T {
    public int $i = 1;
    public ?string $s = null;
    public float $f = 2;
    public array $a = [];
    public int $u;
    protected bool $b = false;
    private string $p = "priv";
    public readonly int $ro;
    function __construct() { $this->ro = 7; }
    function setB($v) { $this->b = $v; return $this->b; }
    function p() { return $this->p; }
}
$t = new T;
try { echo $t->u; } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { $t->i = "abc"; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
$t->i = "42"; var_dump($t->i);
$t->i = 3.0; var_dump($t->i); $t->i = "42";
$t->f = 7; var_dump($t->f);
$t->s = 12; var_dump($t->s);
var_dump($t->setB(1));
try { $t->ro = 8; } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(isset($t->u)); $t->u = 9; var_dump($t->u); unset($t->u); var_dump(isset($t->u));
try { echo $t->u; } catch (Error $e) { echo $e->getMessage(), "\n"; }
$r = &$t->i; $r = "100"; var_dump($t->i);
try { $r = "nope"; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
unset($r);
$t->a[] = 1; $t->i++; var_dump($t->a, $t->i);
$c = clone $t; $c->i = 55; var_dump($t->i, $c->i, $c->p());
var_dump(get_object_vars($t));
var_dump(new T);
echo serialize(new T), "\n";
