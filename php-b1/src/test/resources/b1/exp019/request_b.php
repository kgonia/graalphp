<?php
function readReq() { try { return RQ; } catch (Error $e) { return 'undef'; } }
function readCls() { try { return Shape::KIND . '|' . Shape::make() . '|' . (Shape::make() instanceof Shape ? 'is' : 'not'); } catch (Error $e) { return $e->getMessage(); } }
function readOther() { try { return Other::KIND . Other::make(); } catch (Error $e) { return $e->getMessage(); } }
function readEnum() { try { return Mood::Up->name . Mood::LEVEL; } catch (Error $e) { return $e->getMessage(); } }
echo readReq(), ' ', readCls(), ' ', readOther(), ' ', readEnum(), "\n";
define('RQ', 'b');
class Other { const KIND = 'other'; public static function make() { return '!'; } }
class Shape { const KIND = 'circle'; public static function make() { return 'round'; } }
enum Mood { case Up; const LEVEL = 2; }
echo readReq(), ' ', readCls(), ' ', readOther(), ' ', readEnum(), "\n";
