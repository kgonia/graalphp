<?php
namespace Lib {
    const GREETING = 'hi';
    function greet($who) { return GREETING . ' ' . $who . ' from ' . __NAMESPACE__; }
    class Thing { const KIND = 'thing'; public static function make() { return new static(); } }
    interface Shape {}
}

namespace Lib\Sub {
    use Lib\Thing;
    use function Lib\greet;
    class Circle extends Thing implements \Lib\Shape {}
    function run() {
        echo greet('sub'), "\n";
        echo get_class(Circle::make()), ' ', Circle::KIND, "\n";
        var_dump(Circle::make() instanceof \Lib\Shape);
        echo __FUNCTION__, "\n";
    }
}

namespace {
    use Lib\Sub;
    echo '[', __NAMESPACE__, "]\n";
    Lib\Sub\run();
    echo Lib\greet('global'), "\n";
    echo \Lib\GREETING, ' ', Lib\Thing::KIND, "\n";
    echo get_class(new Sub\Circle()), "\n";
    echo strlen('four'), "\n";
    var_dump(class_exists('lib\sub\circle'), interface_exists('LIB\SHAPE'));
}
