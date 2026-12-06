<?php
$d = new PDO('sqlite:target/w4-pdo-fixture.sqlite');
$d->beginTransaction();
$d->exec('INSERT INTO t VALUES (2)');
$s = $d->query('SELECT count(*) FROM t');
echo $s->fetchColumn(), "\n";
exit(17);
