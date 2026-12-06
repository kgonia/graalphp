<?php
error_reporting(E_ALL & ~E_DEPRECATED);

// P1-7: json_encode, var_dump, print_r, var_export, serialize/unserialize
echo json_encode(new ArrayObject(['a' => 1, 'b' => [2]])), "\n";
echo json_encode(new ArrayObject([10, 20])), "\n";
echo json_encode(new ArrayIterator(['x' => 5])), "\n";
echo json_encode(new ArrayObject(['a' => 1], ArrayObject::STD_PROP_LIST)), "\n";
$bo = new stdClass();
$bo->pub = 7;
echo json_encode(new ArrayObject($bo)), "\n";

class RichAO extends ArrayObject {
    public int $pub = 3;
    private string $sec = 's';
}
$rich = new RichAO(['k' => 9]);
$rich->dyn = 'd';
var_dump($rich);
print_r($rich);
var_export(new ArrayObject([1, 'a' => 2]));
echo "\n";

$dl = new SplDoublyLinkedList();
$dl->push('p');
$dl->push('q');
print_r($dl);
var_dump($dl);

$os = new SplObjectStorage();
$key = new stdClass();
$os[$key] = 'meta';
print_r($os);

$sao = serialize(new ArrayObject([1, 'a' => 2]));
echo $sao, "\n";
echo unserialize($sao)->count(), "\n";

$sdl = serialize($dl);
echo $sdl, "\n";
echo unserialize($sdl)->top(), "\n";

$sos = serialize($os);
$uos = unserialize($sos);
$uos->rewind();
echo $uos->count(), ":", $uos->getInfo(), "\n";
