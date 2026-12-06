<?php
function m(mixed $x): mixed { return $x; }
function ni(?int $x): ?int { return $x; }
function ns(?string $x): ?string { return $x; }
function nb(?bool $x): ?bool { return $x; }
function na(?array $x): ?array { return $x; }
function nf(?float $x): ?float { return $x; }
function bad(): ?int { return "zz"; }
function coerce(): ?int { return "12"; }
var_dump(m(null), m([1]), ni(null), ni("5"), ns(5), nb(0), na(null), nf(3), coerce());
try { ni("x"); } catch (TypeError $e) { echo preg_replace('/, called in.*/', '', $e->getMessage()), "\n"; }
try { na("x"); } catch (TypeError $e) { echo preg_replace('/, called in.*/', '', $e->getMessage()), "\n"; }
try { bad(); } catch (TypeError $e) { echo $e->getMessage(), "\n"; }
