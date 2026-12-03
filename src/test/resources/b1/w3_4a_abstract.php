<?php
abstract class Ab { abstract function f(); static function make() { return new static; } }
interface If1 { function g(); }
trait Tr { function h() { return 'h'; } }
enum_exists('X');
try { new Ab; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { new If1; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { new Tr; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { Ab::make(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
$n = 'Ab';
try { new $n; } catch (Error $e) { echo $e->getMessage(), "\n"; }
final class Fin { final public function f() { return 'fin'; } }
class Conc extends Ab implements If1 { use Tr; function f() { return 'f'; } function g() { return 'g'; } }
$c = new Conc;
echo $c->f(), $c->g(), $c->h(), "\n";
var_dump($c instanceof Ab, $c instanceof If1, $c instanceof Tr);
echo "end\n";
