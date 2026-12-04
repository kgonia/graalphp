<?php

class Box {
    public static int $seq = 0;
    public int $id;
    public function __construct(public int $v = 0, public string $tag = 'none') {
        $this->id = ++self::$seq;
        echo "Box#{$this->id}({$this->v},{$this->tag})\n";
    }
}

class Holder {
    public function __construct(
        public Box $primary = new Box(10, 'promo'),
        public array $extras = [new Box(11, 'arr')],
    ) {}
}

function makeBox(Box $b = new Box(1, 'fn'), Box $c = new Box(tag: 'named', v: 2)): array {
    return [$b, $c];
}

// Lazy fresh object per omitted default parameter; skipped when passed
[$b1, $c1] = makeBox();
[$b2, $c2] = makeBox($b1);
var_dump($b1 === $b2, $c1 === $c2, $b1->id, $c1->id, $c2->id);

// Promoted constructor default params (fresh per instantiation)
$h1 = new Holder();
$h2 = new Holder();
var_dump($h1->primary !== $h2->primary, $h1->primary->v, $h1->extras[0]->v);

// Closure and arrow function default params
$cl = function (Box $b = new Box(3, 'cl')): int { return $b->id; };
$af = fn(Box $b = new Box(4, 'af')): int => $b->id;
var_dump($cl() !== $cl(), $af() !== $af());

// Static variable default (evaluated once)
function cachedBox(): Box {
    static $s = new Box(7, 'static');
    return $s;
}
$s1 = cachedBox();
$s2 = cachedBox();
var_dump($s1 === $s2, $s1->v);

// Global const & define() with new
const G_BOX = new Box(9, 'const');
define('D_BOX', new Box(10, 'define'));
var_dump(G_BOX->v, G_BOX === G_BOX, D_BOX->v, D_BOX === D_BOX);

// Nested new with named arg
class Pair {
    public function __construct(public Box $a, public Box $b) {}
}
function makePair(Pair $p = new Pair(new Box(20, 'p1'), b: new Box(21, 'p2'))): Pair {
    return $p;
}
function makeOneNamed(Box $b = new Box(tag: 'named', v: 2)): Box {
    return $b;
}
$p = makePair();
$n = makeOneNamed();
var_dump($p->a->v, $p->b->v, $n->v, $n->tag);

// Enum property access in constant expression (and non-enum rejection)
enum Tag { case Alpha; }
const TAG_NAME = Tag::Alpha->name;
const TAG_SAFE = Tag::Alpha?->name;
const NULL_SAFE = null?->name;
var_dump(TAG_NAME, TAG_SAFE, NULL_SAFE);

// Attribute argument containing new
#[MyAttr(new Box(99, 'attr'))]
class Annotated {}
var_dump(class_exists(Annotated::class));
