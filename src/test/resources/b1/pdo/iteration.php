<?php
$d = new PDO('sqlite::memory:');
$s = $d->prepare('SELECT :n AS id UNION ALL SELECT :n+1 UNION ALL SELECT :n+2');
$n = 4;
$s->bindParam('n', $n, PDO::PARAM_INT);
$s->execute();
$s->debugDumpParams();
$s->setFetchMode(PDO::FETCH_COLUMN, 0);
foreach ($s as $key => $value) {
    echo "$key=$value\n";
    break;
}
var_dump($s->fetchColumn());
$it = $s->getIterator();
unset($s, $d);
var_dump(get_class($it), $it->valid(), $it->current(), $it->key());
$it->next();
var_dump($it->valid());
