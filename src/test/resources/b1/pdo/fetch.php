<?php
class Person {
    public $id;
    public $name;
    public $seen;
    function __construct($prefix = '') { $this->seen = $prefix . $this->name; }
}
function basicRows($d, $q) {
    var_dump($d->query($q)->fetch());
    var_dump($d->query($q, PDO::FETCH_COLUMN, 1)->fetchAll());
    var_dump($d->query($q)->fetchAll(PDO::FETCH_KEY_PAIR));
    var_dump($d->query($q)->fetchAll(PDO::FETCH_COLUMN, 1));
}
function objectRows($d, $q) {
    $s = $d->query($q);
    $p = $s->fetchObject('Person', ['!']);
    var_dump($p->id, $p->name, $p->seen);
    $s = $d->query($q);
    $objects = $s->fetchAll(PDO::FETCH_CLASS, 'Person', ['#']);
    $p = $objects[1];
    var_dump($p->seen);
    $s = $d->query($q);
    $mode = PDO::FETCH_CLASS | PDO::FETCH_PROPS_LATE;
    $late = $s->fetchAll($mode, 'Person', ['#']);
    $p = $late[1];
    var_dump($p->name);
    var_dump($p->seen);
    var_dump($d->query($q)->fetch(PDO::FETCH_OBJ)->name);
}
function boundRows($d, $q) {
    $s = $d->query($q);
    $s->bindColumn('name', $name);
    $s->bindColumn(1, $id, PDO::PARAM_INT);
    $ok = $s->fetch(PDO::FETCH_BOUND);
    var_dump($ok, $id, $name);
    $target = new Person();
    $s->setFetchMode(PDO::FETCH_INTO, $target);
    $p = $s->fetch();
    var_dump($p === $target, $target->name);
}
function groupedRows($d, $q) {
    $group = "SELECT 'a' AS g, 1 AS n UNION ALL SELECT 'a', 2 UNION ALL SELECT 'b', 3";
    var_dump($d->query($group)->fetchAll(PDO::FETCH_GROUP | PDO::FETCH_COLUMN));
    var_dump($d->query($group)->fetchAll(PDO::FETCH_UNIQUE | PDO::FETCH_ASSOC));
    var_dump($d->query($group)->fetchAll(PDO::FETCH_GROUP | PDO::FETCH_NUM));
    $s = $d->query($q);
    var_dump($s->fetchAll(PDO::FETCH_FUNC, fn($id, $name) => $name . $id));
    var_dump($d->query("SELECT 1 AS a, 2 AS a")->fetch(PDO::FETCH_NAMED));
}
$d = new PDO('sqlite::memory:');
$q = "SELECT 1 AS id, 'Ada' AS name UNION ALL SELECT 2, 'Lin'";
basicRows($d, $q);
objectRows($d, $q);
boundRows($d, $q);
groupedRows($d, $q);
$d->setAttribute(PDO::ATTR_CASE, PDO::CASE_UPPER);
$d->setAttribute(PDO::ATTR_STRINGIFY_FETCHES, true);
var_dump($d->query($q)->fetch(PDO::FETCH_ASSOC));
