<?php
// exp020 --mode=freeze bootstrap: classes whose statics, self:: and parent:: sites every request links again
class Cfg {
    public static $count = 0;
    protected static $items = [];
    private static $secret = 'boot-secret';
    protected const LEVEL = 'boot-level';
    public static function add($x) { self::$items[] = $x; self::$count++; return self::$count; }
    public static function items() { return implode(',', self::$items) . '#' . self::$secret . '#' . self::LEVEL; }
    public static function rotate($s) { self::$secret = $s; }
    protected static function hidden() { return 'hidden<' . static::class . '>'; }
}
class CfgChild extends Cfg {
    public static function both() { return parent::$count . '/' . self::$count . '/' . parent::items() . '/' . parent::hidden() . '/' . self::LEVEL; }
    public static function bump() { parent::$count += 100; self::$items[] = 'child'; }
}
Cfg::add('boot');
