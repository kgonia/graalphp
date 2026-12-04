<?php
interface Marker {}
#[Attribute(Attribute::TARGET_ALL | Attribute::IS_REPEATABLE)]
class Tag implements Marker {
    public function __construct(public string $label, public int $n = 0) {}
}
#[Tag('first'), Tag('second', n: self::N)]
class Model {
    #[Tag('constant')] final protected const N = 8;
    #[Tag('prop')] private string $title = 'before';
    private static int $counter = 4;
    public ?int $nullable;
    public function __construct(#[Tag('promoted')] public int $id = 4) {}
    #[Tag('method')] public function work(#[Tag('param')] $p) {}
}
#[Tag('function')] function labelled() {}
function attributes($r) {
    foreach ($r->getAttributes(Marker::class, ReflectionAttribute::IS_INSTANCEOF) as $a) {
        $tag = $a->newInstance();
        var_dump($a->getName(), $a->getArguments(), $a->getTarget(), $a->isRepeated(), $tag->label, $tag->n);
    }
}
function properties($r, $obj) {
    $p = new ReflectionProperty(Model::class, 'title');
    var_dump($p->isDefault(), $p->isPrivate(), $p->hasType(), $p->getType()->getName(), $p->hasDefaultValue(), $p->getDefaultValue());
    var_dump($p->getValue($obj)); $p->setValue($obj, 'after'); var_dump($p->getValue($obj));
    $p = $r->getProperty('nullable'); var_dump($p->hasDefaultValue(), $p->isInitialized($obj));
    var_dump($r->getDefaultProperties(), $r->getStaticProperties());
    $r->setStaticPropertyValue('counter', 5);
    $p = $r->getProperty('counter'); var_dump($p->isStatic(), $p->getValue(), $r->getStaticPropertyValue('missing', 6));
    $p->setValue(null, 7); var_dump($r->getStaticPropertyValue('counter'));
    foreach ($r->getProperties(ReflectionProperty::IS_PRIVATE) as $p) echo $p->name, "\n";
}
function constants($r) {
    $c = new ReflectionClassConstant(Model::class, 'N');
    var_dump($c->getDeclaringClass()->name, $c->getValue(), $c->isProtected(), $c->isFinal(), $c->getModifiers(),
        $r->getReflectionConstants(ReflectionClassConstant::IS_PUBLIC), $r->getReflectionConstant('no'));
}
$r = new ReflectionClass(Model::class);
var_dump(count($r->getAttributes('tag')), count($r->getAttributes('Missing')));
attributes($r); attributes($r->getProperty('title')); attributes($r->getReflectionConstant('N'));
attributes($r->getMethod('work')); attributes(new ReflectionParameter([Model::class, 'work'], 0));
attributes(new ReflectionFunction('labelled'));
properties($r, new Model); constants($r);

function internalMetadata() {
    $tag = new ReflectionClass(Tag::class);
    $attrs = $tag->getAttributes(Attribute::class);
    $a = $attrs[0];
    var_dump($a->name);
    $marker = $a->newInstance();
    var_dump($marker->flags);
}
function reflectedProperties() {
    $p = new ReflectionProperty(ReflectionMethod::class, 'name');
    $owner = $p->getDeclaringClass();
    var_dump($owner->name);
    var_dump((string)$p->getType());
    var_dump($p->hasDefaultValue());
    $r = new ReflectionClass(Model::class);
    try { $r->name = 'bad'; } catch (ReflectionException $e) { echo $e->getMessage(), "\n"; }
    var_dump($r->name);
}
internalMetadata(); reflectedProperties();
