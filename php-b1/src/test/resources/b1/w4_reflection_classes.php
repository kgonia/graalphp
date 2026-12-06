<?php
namespace App;
interface Service { public function id(): string; }
trait Label { public function label() { return 'label'; } }
abstract class Base { protected const PIN = 12; private $hidden; }
final class Clock implements Service { public function id(): string { return 'clock'; } }
final class Job extends Base {
    use Label;
    public const CODE = 7;
    public function __construct(public readonly Clock $clock, public string $tag = 'ok') {}
}
readonly class Token { public function __construct(public int $n) {} }

// The constructor-injection path used by Illuminate\Container\Container::build.
function build(string $class) {
    $r = new \ReflectionClass($class);
    if (!$r->isInstantiable()) throw new \Exception('unbound');
    $ctor = $r->getConstructor();
    if ($ctor === null) return $r->newInstance();
    $args = [];
    foreach ($ctor->getParameters() as $p) {
        $type = $p->getType();
        $args[] = $type->isBuiltin() ? $p->getDefaultValue() : build($type->getName());
    }
    return $r->newInstanceArgs($args);
}
function inspect($job) {
    $r = new \ReflectionObject($job);
    var_dump($r->name);
    var_dump($r->getShortName());
    var_dump($r->getNamespaceName());
    var_dump($r->inNamespace());
    var_dump($r->getParentClass()->name);
    var_dump($r->isSubclassOf(new \ReflectionClass(Base::class)));
    var_dump($r->isFinal());
    var_dump($r->isInstance($job));
    var_dump($r->getModifiers());
    var_dump($r->getTraitNames());
    var_dump($r->getTraits()[Label::class]->name);
    var_dump($r->getConstants());
    var_dump($r->getConstant('PIN'));
    var_dump($r->hasProperty('hidden'));
    var_dump($r->hasMethod('LABEL'));
}
function lifecycle($job) {
    $r = new \ReflectionClass(Job::class);
    $p = $r->getProperty('clock');
    $bare = $r->newInstanceWithoutConstructor();
    var_dump($p->isReadOnly());
    var_dump($p->isPromoted());
    var_dump($p->getModifiers());
    var_dump($p->isInitialized($bare));
    $p->setValue($bare, $job->clock);
    var_dump($p->isInitialized($bare));
    var_dump($bare->clock->id());
    $fresh = $r->newInstanceArgs(['tag' => 'named', 'clock' => $job->clock]);
    var_dump($fresh->tag);
    var_dump($r->newInstance($job->clock)->tag);
}
function hierarchy() {
    $c = new \ReflectionClass(Clock::class);
    var_dump($c->getInterfaces()[Service::class]->name);
    var_dump($c->getInterfaceNames());
    var_dump($c->implementsInterface(Service::class));
    $r = new \ReflectionClass(Token::class);
    var_dump($r->isReadOnly());
    var_dump($r->getModifiers());
    var_dump($r->isUserDefined());
    var_dump($r->getFileName());
    var_dump($r->getStartLine());
    var_dump($r->getEndLine());
    var_dump(extension_loaded('Reflection'));
    var_dump(extension_loaded('reflection'));
    var_dump(interface_exists('Reflector'));
}
$job = build(Job::class);
echo $job->clock->id(), '/', $job->tag, "\n";
inspect($job); lifecycle($job); hierarchy();

// Illuminate's container exposes array bindings through $this[$key].
class Bindings implements \ArrayAccess {
    private array $entries = [];
    public function put($name, $value) { $this[$name] = $value; }
    public function offsetSet(mixed $key, mixed $value): void { $this->entries[$key] = $value; }
    public function offsetGet(mixed $key): mixed { return $this->entries[$key]; }
    public function offsetExists(mixed $key): bool { return isset($this->entries[$key]); }
    public function offsetUnset(mixed $key): void { unset($this->entries[$key]); }
}
$b = new Bindings;
$b->put('service', $job);
var_dump($b['service'] === $job);
class Explicit { public $x; function __construct($x) { $this->x = $x; } }
var_dump((new \ReflectionParameter([Explicit::class, '__construct'], 0))->isPromoted());
var_dump((new \ReflectionProperty(Explicit::class, 'x'))->isPromoted());
