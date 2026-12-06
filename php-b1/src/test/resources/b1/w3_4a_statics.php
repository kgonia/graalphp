<?php
class Model {
    protected static $count = 0;
    public static $registry = [];
    const TABLE = 'models';
    private const SECRET = 's';
    public static function create() { static::$count++; self::$registry[] = static::class; return new static(); }
    public static function table() { return static::TABLE; }
    public static function count() { return static::$count; }
    public function who() { return get_called_class() . "/" . get_class($this) . "/" . get_class(); }
    public static function secret() { return self::SECRET; }
}
class User extends Model { const TABLE = 'users'; protected static $count = 100; }
class Post extends Model {}
$u = User::create(); $p = Post::create(); Post::create();
echo get_class($u), " ", get_class($p), "\n";
echo User::table(), " ", Post::table(), " ", Model::table(), "\n";
echo User::count(), " ", Post::count(), " ", Model::count(), "\n";
print_r(Model::$registry);
echo $u->who(), "\n";
echo User::secret(), "\n";
try { echo Model::SECRET; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { echo Model::$count; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { echo Model::$nope; } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { echo Model::NOPE; } catch (Error $e) { echo $e->getMessage(), "\n"; }
var_dump(isset(User::$registry), isset(User::$nope), isset(Model::$count));
Model::$registry['k'] = 'v';
Model::$registry['k'] .= 'w';
echo Model::$registry['k'], " ", User::$registry['k'], "\n";
try { unset(Model::$registry); } catch (Error $e) { echo $e->getMessage(), "\n"; }
$cls = 'User';
echo $cls::TABLE, " ", $cls::table(), " ", $u::TABLE, " ", $u::class, " ", User::class, "\n";
echo constant('User::TABLE'), "\n";
class A { public static function make() { return static::name(); } public static function name() { return "A"; }
          public static function viaParent() { return 'x'; } }
class B extends A { public static function name() { return "B"; }
          public static function viaParent() { return parent::make(); } }
echo B::make(), " ", A::make(), " ", B::viaParent(), "\n";
echo call_user_func(['B', 'make']), " ", call_user_func('B::make'), " ", call_user_func([new B, 'make']), "\n";
interface HasName { const PREFIX = 'pre'; public function name(): string; }
interface Named extends HasName { }
trait Greets {
    public static $greeted = 0;
    protected $greeting = 'Hello';
    public function greet() { self::$greeted++; return $this->greeting . ", " . $this->name() . " from " . self::class . "/" . static::class . "/" . __CLASS__ . "/" . __TRAIT__; }
    abstract public function name(): string;
}
trait Loud { public function greet() { return "LOUD"; } public function shout() { return strtoupper($this->greet()); } }
class Person implements Named {
    use Greets, Loud { Greets::greet insteadof Loud; Loud::greet as protected loudGreet; shout as public yell; }
    public function __construct(private string $n) {}
    public function name(): string { return $this->n . self::PREFIX; }
    public function both() { return $this->loudGreet(); }
}
class Kid extends Person {}
$k = new Kid("kid");
echo $k->greet(), "\n", $k->yell(), "\n", $k->both(), "\n";
echo Person::$greeted, " ", Kid::$greeted, "\n";
var_dump($k instanceof HasName, $k instanceof Named);
print_r(class_implements($k)); print_r(class_uses($k)); print_r(class_uses('Person')); print_r(class_parents($k));
print_r(get_class_methods('Kid'));
var_dump(method_exists($k, 'loudGreet'), method_exists('Kid', 'shout'), property_exists('Kid', 'greeting'), property_exists($k, 'n'));
var_dump(get_class_vars('User'));
var_dump(is_a($k, 'Person'), is_a('Kid', 'Named', true), is_subclass_of($k, 'Kid'), is_subclass_of('Kid', 'Person'));
var_dump(class_exists('Named'), interface_exists('Named'), trait_exists('Greets'), class_exists('Greets'));
