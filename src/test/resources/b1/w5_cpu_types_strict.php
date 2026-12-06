<?php
declare(strict_types=1);
function ni(?int $x): ?int { return $x; }
function nf(?float $x): ?float { return $x; }
function ret(): ?string { return 5; }
var_dump(ni(null), ni(5), nf(5));
try { ni("5"); } catch (TypeError $e) { echo preg_replace('/, called in.*/', '', $e->getMessage()), "\n"; }
try { ret(); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
