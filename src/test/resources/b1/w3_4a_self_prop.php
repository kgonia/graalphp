<?php
// P0-3: properties typed self or parent (instance, static, inherited, and resolved TypeError messages)
class Reg {
    private static ?self $instance = null;
    static function get(): self {
        if (self::$instance === null) { self::$instance = new self; }
        return self::$instance;
    }
}
class Base {}
class Node extends Base {
    public ?self $next = null;
    public parent $up;
}
class SubNode extends Node {}

var_dump(Reg::get() === Reg::get());
$n = new Node;
$n->next = new SubNode;
$n->up = new Base;
var_dump($n->next instanceof Node, $n->up instanceof Base);
$s = new SubNode;
$s->next = new Node;
var_dump($s->next instanceof Node);
try { $n->next = 1; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { $n->up = 1; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { $s->next = "bad"; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
