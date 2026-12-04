<?php
class MagicAfterUnset {
    public readonly int $p;
    function clear() { unset($this->p); }
    function __set($n, $v) { echo "set\n"; }
    function __get($n) { echo "get\n"; return 4; }
    function __unset($n) { echo "unset\n"; }
    function __isset($n) { echo "isset\n"; return true; }
}
$c = new MagicAfterUnset;
$c->clear();
try { $c->p = 1; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { unset($c->p); } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(isset($c->p), empty($c->p));

class MagicFresh {
    public readonly int $p;
    function __unset($n) { echo "magic:$n\n"; }
    function __set($n, $v) { echo "set:$n\n"; }
}
$f = new MagicFresh;
try { unset($f->p); } catch (Throwable $e) { echo $e->getMessage(), "\n"; }
try { $f->p = 1; } catch (Throwable $e) { echo $e->getMessage(), "\n"; }

class NoMagicAfterUnset {
    public readonly int $p;
    function clear() { unset($this->p); }
}
$n = new NoMagicAfterUnset;
$n->clear();
try { unset($n->p); echo "ok\n"; } catch (Error $e) { echo $e->getMessage(), "\n"; }
