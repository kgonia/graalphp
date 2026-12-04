<?php
class CustomStmt extends PDOStatement {
    public $tag;
    protected function __construct($tag) { $this->tag = $tag; }
}
class CustomDb extends PDO { public $statement; }
$db = new CustomDb('sqlite::memory:');
$db->setAttribute(PDO::ATTR_STATEMENT_CLASS, [CustomStmt::class, ['custom']]);
$s = $db->prepare('SELECT :value AS n');
$v = 3;
$s->bindParam('value', $v);
var_dump($v);
$v = 4;
$s->execute();
var_dump($v, get_class($s), $s->tag, $s->fetchColumn());
try { $s->queryString = 'changed'; } catch (Error $e) { echo get_class($e), "\n"; }
var_dump($s->queryString);
var_dump($s->getAttribute(Pdo\Sqlite::ATTR_READONLY_STATEMENT));
$db->statement = $s;
$it = $db->query('SELECT 1 AS a, 2 AS b UNION ALL SELECT 3, 4');
$r = $it->fetch(PDO::FETCH_LAZY);
var_dump(get_class($r), $r->a, $r['b'], $r[1], isset($r->z));
$r2 = $it->fetch(PDO::FETCH_LAZY);
var_dump($r === $r2, $r->a);
$it->fetch();
var_dump($r->a);
$db->exec('BEGIN');
var_dump($db->inTransaction());
$db->exec('CREATE TABLE t(v)');
$db->commit();
$writer = $db->prepare('WITH c(v) AS (SELECT 2) INSERT INTO t SELECT v FROM c');
var_dump($writer->getAttribute(Pdo\Sqlite::ATTR_READONLY_STATEMENT));
var_dump($db->inTransaction());
$db->exec('SAVEPOINT outer_transaction');
var_dump($db->inTransaction());
$db->exec('RELEASE outer_transaction');
var_dump($db->inTransaction());
