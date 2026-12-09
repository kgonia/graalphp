<?php
define('BOOT_C', 'boot');
const BOOT_ARR = ['x' => [1, 2]];
class Boot {
    const K = 'k';
    public static function make(): static { return new static(); }
    public static function name() { return static::class; }
}
class BootChild extends Boot {}
enum BootSuit: string { case A = 'a'; case B = 'b'; const DEF = self::A; }
interface BootI {}
class BootImpl implements BootI {}
$GLOBALS['boot_obj'] = new BootChild();
$GLOBALS['boot_case'] = BootSuit::B;
