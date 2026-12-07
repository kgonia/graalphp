<?php
class L { static function load($c) { echo "cb $c\n"; if ($c === 'Made') { eval('class Made {}'); } } }
ini_set('unserialize_callback_func', 'L::load');
var_dump(unserialize('O:4:"Made":0:{}'));
var_dump(unserialize('O:4:"Gone":0:{}'));
ini_set('unserialize_callback_func', 'L::none');
try { unserialize('O:5:"Gone2":0:{}'); } catch (Error $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
class P { function go() { return array_map('self::sq', [2]); } private static function sq($x) { return $x * $x; }
  function inst() { return array_map(['self', 'me'], [1]); } function me($x) { return get_class($this) . $x; }
  static function none() { try { return array_map('parent::x', [1]); } catch (TypeError $e) { return [$e->getMessage()]; } } }
echo implode(",", (new P)->go()), "\n", implode(",", (new P)->inst()), "\n", implode(",", P::none()), "\n";
try { array_map('self::x', [1]); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
try { usort($a, 'self::x'); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
