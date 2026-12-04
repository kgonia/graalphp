<?php
// Supplement core's arity and parameter-name tables with the declaration types and unevaluated defaults
// that ext/reflection exposes. Run with the reference CLI and redirect stdout to core/reflection-arginfo.txt.
function signature(ReflectionFunctionAbstract $f, string $name): void {
    $fields = [$name, $f instanceof ReflectionMethod ? $f->getModifiers() : 0,
        $f->getNumberOfRequiredParameters(), (string)$f->getReturnType()];
    foreach ($f->getParameters() as $p) {
        $default = '';
        if ($p->isDefaultValueAvailable()) {
            $constant = $p->isDefaultValueConstant();
            $v = $constant ? null : $p->getDefaultValue();
            $default = match (true) {
                $constant => 'c' . $p->getDefaultValueConstantName(),
                is_null($v) => 'n', is_bool($v) => $v ? 't' : 'f', is_int($v) => 'i' . $v,
                is_float($v) => 'd' . $v, is_string($v) => 's' . base64_encode($v),
                $v === [] => 'a', default => throw new RuntimeException($name),
            };
        }
        $fields[] = implode(' ', [(string)$p->getType(), ($p->isPassedByReference() ? '&' : '')
            . ($p->isVariadic() ? '...' : '') . $p->getName(), $default]);
    }
    echo rtrim(implode("\t", array_map(fn($v) => rtrim((string)$v), $fields)), "\t"), "\n";
}
$functions = get_defined_functions()['internal'];
sort($functions);
foreach ($functions as $name) if (!str_starts_with($name, 'ast\\')) signature(new ReflectionFunction($name), $name);
foreach (array_merge(get_declared_classes(), get_declared_interfaces()) as $name) {
    $r = new ReflectionClass($name);
    if (!$r->isInternal()) continue;
    foreach ($r->getMethods() as $m) {
        if ($m->getDeclaringClass()->getName() === $name) signature($m, "$name::{$m->name}");
    }
}
