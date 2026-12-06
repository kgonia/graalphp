<?php
$d = new PDO('sqlite:target/w4-pdo-fixture.sqlite');
$d->exec('CREATE TABLE IF NOT EXISTS t (v)');
$d->beginTransaction();
$d->exec('INSERT INTO t VALUES (1)');
$s = $d->query('SELECT count(*) FROM t');
unset($d);
var_dump($s->fetchColumn());
