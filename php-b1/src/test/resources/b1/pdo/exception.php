<?php
function reportFailure($e) { echo get_class($e), ':', $e->getCode(), "\n"; }
set_exception_handler('reportFailure');
$d = new PDO('sqlite:target/w4-pdo-fixture.sqlite');
$d->beginTransaction();
$d->exec('INSERT INTO t VALUES (3)');
$s = $d->query('SELECT * FROM t');
$d->query('SELECT * FROM missing');
