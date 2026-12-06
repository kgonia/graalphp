<?php
declare(strict_types=1);
class S { public int $i = 0; public float $f = 0.0; public ?string $s = null; }
$s = new S;
try { $s->i = "5"; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
$s->f = 5; var_dump($s->f);
try { $s->s = 5; } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
var_dump($s);
