<?php
// exp020 Part 2: self:: and parent:: sites in methods of one class (static calls, class constants, instanceof)
class Base {
    public const PUB = 'B-pub';
    protected const PROT = 'B-prot';
    private const PRIV = 'B-priv';
    #[\Deprecated("use PUB")]
    public const OLD = 'B-old';
    public static function pub() { return 'Base::pub<' . static::class . '>'; }
    protected static function prot() { return 'Base::prot<' . static::class . '>'; }
    private static function priv() { return 'Base::priv<' . static::class . '>'; }
    public function inst() { return 'Base::inst<' . static::class . ',' . (isset($this) ? get_class($this) : '-') . '>'; }
    protected function protInst() { return 'Base::protInst<' . get_class($this) . '>'; }
    private function privInst() { return 'Base::privInst<' . get_class($this) . '>'; }
    public static function create() { return new static(); }
    public static function make() { return new self(); }
    public static function who() { return static::class . '/' . get_called_class() . '/' . self::class; }
    public static function consts() { return self::PUB . self::PROT . self::PRIV . static::PUB . Base::PRIV; }
    public static function calls() { return self::pub() . self::prot() . self::priv() . static::pub() . Base::priv(); }
    public function instCalls() { return self::inst() . self::protInst() . self::privInst() . Base::privInst(); }
    public static function isSelf($o) { return $o instanceof self ? 'self' : 'other'; }
    public static function old() { return self::OLD; }
    public static function __callStatic($n, $a) { return "Base::__callStatic($n)<" . static::class . '>'; }
    public function __call($n, $a) { return "Base::__call($n)<" . get_class($this) . '>'; }
}
class Child extends Base {
    public const PUB = 'C-pub';
    protected const PROT = 'C-prot';
    public static function pub() { return 'Child::pub<' . static::class . '>'; }
    public static function consts() { return self::PUB . self::PROT . parent::PUB . parent::PROT . Base::PROT . static::PUB . '|' . parent::consts(); }
    public static function calls() { return self::pub() . parent::pub() . parent::prot() . self::prot() . Base::pub() . '|' . parent::calls(); }
    public static function privParent() { return parent::priv(); }
    public static function privConst() { return parent::PRIV; }
    public static function missing() { return parent::nothing() . self::nothing(); }
    public function instCalls() { return parent::inst() . self::inst() . parent::protInst() . Base::inst() . '|' . parent::instCalls(); }
    public function privInstParent() { return parent::privInst(); }
    public static function staticInst() { return parent::inst(); }
    public static function who() { return 'Child:' . parent::who() . ',' . self::class . ',' . parent::class; }
    public static function isParent($o) { return ($o instanceof parent ? 'parent' : 'other') . ($o instanceof self ? '+self' : ''); }
    public static function selfCreate() { return get_class(self::create()) . get_class(parent::create()) . get_class(parent::make()) . get_class(static::create()); }
}
class GrandChild extends Child {
    protected const PROT = 'G-prot';
    public static function pub() { return 'GrandChild::pub<' . static::class . '>'; }
    public static function up() { return parent::calls() . '#' . parent::consts(); }
}
class Unrelated { public static function call() { return Base::prot(); } public static function con() { return Base::PROT; } }

for ($i = 0; $i < 3; $i++) {
    echo Base::consts(), ' ', Child::consts(), ' ', GrandChild::consts(), "\n";
    echo Base::calls(), "\n", Child::calls(), "\n", GrandChild::calls(), "\n", GrandChild::up(), "\n";
    echo (new Child)->instCalls(), "\n", (new GrandChild)->instCalls(), "\n", (new Base)->instCalls(), "\n";
    echo Base::who(), ' ', Child::who(), ' ', GrandChild::who(), ' ', Child::selfCreate(), ' ', GrandChild::selfCreate(), "\n";
    echo Base::isSelf(new Child), Base::isSelf(new Unrelated), Child::isParent(new Base), Child::isParent(new GrandChild), Child::isParent(null), "\n";
    echo Unrelated::call(), ' ', Child::missing(), ' ', (new Child)->privInstParent(), "\n";
    try { echo Child::privParent(); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { echo Child::privConst(); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { echo Unrelated::con(); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    try { echo Child::staticInst(); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
    echo Base::old(), "\n";
}

// a trait's self:: and parent:: name each using class (no fixed scope)
trait T {
    public static function tself() { return self::class . ':' . self::K . ':' . self::tk() . ':' . static::class; }
    public function tparent() { return parent::hello() . '/' . parent::PK; }
    private static function tk() { return 'tk<' . self::class . '>'; }
}
class TP1 { const PK = 'pk1'; public function hello() { return 'hello1'; } }
class TP2 { const PK = 'pk2'; protected function hello() { return 'hello2'; } }
class TU1 extends TP1 { use T; const K = 'k1'; }
class TU2 extends TP2 { use T; const K = 'k2'; }
class TU3 extends TU1 {}
for ($i = 0; $i < 2; $i++) echo TU1::tself(), ' ', TU2::tself(), ' ', TU3::tself(), ' ', (new TU1)->tparent(), ' ', (new TU2)->tparent(), "\n";

// static calls forward the called class; parent::__construct and non-static parent calls keep $this
class PBase {
    public $log = [];
    public function __construct($x) { $this->log[] = 'PBase(' . $x . ')<' . static::class . '>'; }
    public function m() { return 'PBase::m<' . get_class($this) . ',' . static::class . '>'; }
    public static function sm() { return 'PBase::sm<' . static::class . '>'; }
}
class PChild extends PBase {
    public function __construct($x) { parent::__construct($x . '+'); self::note($this); }
    private static function note($o) { $o->log[] = 'note<' . static::class . '>'; }
    public function m() { return 'PChild::m|' . parent::m() . '|' . self::sm() . '|' . parent::sm(); }
}
class PGrand extends PChild {}
for ($i = 0; $i < 2; $i++) {
    $p = new PGrand($i);
    echo json_encode($p->log), ' ', $p->m(), ' ', (new PChild('c'))->m(), "\n";
    try { echo PChild::m(); } catch (Error $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; }
}

// enums and interfaces: self:: constants and cases in methods
interface HasK { const IK = 'ik'; public static function k(); }
enum Suit: string implements HasK {
    case Hearts = 'H';
    case Spades = 'S';
    const Wild = self::Spades;
    private const SECRET = 'sec';
    public static function k() { return self::IK . self::SECRET . self::Wild->value . self::Hearts->name . self::from('H')->name; }
    public function color() { return $this === self::Hearts ? 'Red' : 'Black'; }
}
for ($i = 0; $i < 2; $i++) echo Suit::k(), ' ', Suit::Hearts->color(), Suit::Wild->color(), ' ', HasK::IK, "\n";

// an autoloaded parent: self:: and parent:: sites resolve after the autoload, from each request's own classes
spl_autoload_register(function ($c) {
    echo "autoload($c)\n";
    if ($c === 'LazyBase') eval('class LazyBase { protected const LC = "lc"; protected static function lm() { return "lm<" . static::class . ">"; } }');
});
class LazyChild extends LazyBase { public static function go() { return parent::LC . self::LC . parent::lm() . self::lm(); } }
echo LazyChild::go(), LazyChild::go(), "\n";

// a destructor running a self:: call while the request shuts down
class Dtor {
    private static function tag() { return 'tag<' . static::class . '>'; }
    private const D = 'd';
    public function __destruct() { echo 'destruct ', self::tag(), self::D, "\n"; }
}
class DtorChild extends Dtor {}
$keep = new DtorChild();
