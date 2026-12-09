<?php
function readReq() { try { return RQ; } catch (Error $e) { return 'undef'; } }
function readCls() { try { return Shape::KIND . '|' . Shape::make() . '|' . (Shape::make() instanceof Shape ? 'is' : 'not'); } catch (Error $e) { return $e->getMessage(); } }
function readOther() { try { return Other::KIND . Other::make(); } catch (Error $e) { return $e->getMessage(); } }
function readEnum() { try { return Mood::Up->name . Mood::LEVEL; } catch (Error $e) { return $e->getMessage(); } }
echo readReq(), ' ', readCls(), ' ', readOther(), ' ', readEnum(), "\n";
define('RQ', 'a');
class Shape { const KIND = 'square'; public static function make() { return new self(); } public function __toString(): string { return 'sq'; } }
enum Mood { case Up; case Down; const LEVEL = 1; }
$keep = Mood::Down;
echo readReq(), ' ', readCls(), ' ', readOther(), ' ', readEnum(), "\n";
echo readReq(), ' ', readCls(), ' ', readOther(), ' ', readEnum(), "\n";
