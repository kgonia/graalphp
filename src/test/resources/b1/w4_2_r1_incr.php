<?php
class ExtIncr { function __construct(public readonly array $x = []) {} }
$e = new ExtIncr;
try { $e->x++; } catch (TypeError $ex) { echo "type\n"; } catch (Error $ex) { echo "readonly\n"; }
try { --$e->x; } catch (TypeError $ex) { echo "type\n"; } catch (Error $ex) { echo "readonly\n"; }

final class DirectOpOrder {
    function __construct(public readonly array $a, public readonly int $x) {}
    function inc() { $this->a++; }
    function add() { $this->a += 1; }
    function div() { $this->x /= 0; }
}
$c = new DirectOpOrder([], 1);
try { $c->inc(); } catch (Throwable $ex) { echo get_class($ex), ' ', $ex->getMessage(), "\n"; }
try { $c->add(); } catch (Throwable $ex) { echo get_class($ex), ' ', $ex->getMessage(), "\n"; }
try { $c->div(); } catch (Throwable $ex) { echo get_class($ex), ' ', $ex->getMessage(), "\n"; }
