<?php
$GLOBALS['db'] = new PDO('sqlite::memory:');
$GLOBALS['db']->exec('CREATE TABLE t (v)');
$GLOBALS['keep'] = new class {
    public function __destruct() { echo "destructed\n"; }
};
echo "body\n";
