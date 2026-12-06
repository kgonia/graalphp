<?php
// P1-3: abstract and interface methods in reflection and static calls
interface Shape {
    function area(): float;
    static function make(): static;
}
abstract class Base implements Shape {
    abstract protected function secret();
    static function ownMethods() { return get_class_methods(self::class); }
}
var_dump(
    method_exists('Base', 'secret'),
    method_exists('Base', 'area'),
    method_exists('Shape', 'area'),
    get_class_methods('Shape'),
    get_class_methods('Base'),
    Base::ownMethods(),
    is_callable('Base::make')
);
try { Base::make(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { Shape::make(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
