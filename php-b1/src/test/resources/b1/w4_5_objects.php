<?php
interface Left {}
interface Right {}
class Sample implements Left, Right {
    public private(set) int $x = 2;
    public string $log = '';
    public int $backed {
        set (int $next) { $this->log .= 's'; $this->backed = $next + 1; }
        get { $this->log .= 'g'; return $this->backed; }
    }
    public int $computed { get => $this->x * 3; }
    public readonly int $r;
    public const string LABEL = 'sample';
    public function __construct() { $this->r = 3; }
    public function __clone() { $this->log .= 'c'; }
    public function fork() { return clone($this, ['r' => 4, 'x' => 9]); }
}
#[Deprecated]
function oldFn() {}
#[NoDiscard]
function kept() { return 7; }
function label(Left&Right $value) { return $value::LABEL; }
$o = new Sample;
$o->backed = 3;
var_dump($o->backed, $o->computed, $o->log);
$n = $o->fork();
var_dump($n->x, $o->x, $n->r, $n->log, (clone($o))->log, kept(), label($o));
try { $o->x = 8; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { label(new stdClass); } catch (TypeError $e) { echo get_class($e), "\n"; }
