<?php
function inspectArgs($a, $b = 2, ...$rest) {
    $b = 5;
    var_dump(func_num_args(), func_get_arg(0));
    if (func_num_args() > 1) var_dump(func_get_arg(1));
    foreach ([-1, 100] as $i) try { func_get_arg($i); } catch (ValueError $e) { echo $e->getMessage(), "\n"; }
}
inspectArgs(4);
inspectArgs(6, 8, 10, extra: 7);
try { func_num_args(); } catch (Error $e) { echo $e->getMessage(), "\n"; }
try { func_get_arg(0); } catch (Error $e) { echo $e->getMessage(), "\n"; }
function extractMode($mode) {
    $x = 0;
    $src = ['x' => 1, 'y' => 2, '9abc' => 3, 4 => 5, 'a b' => 6];
    echo extract($src, $mode, 'p'), " ";
    unset($mode, $src);
    echo json_encode(get_defined_vars()), "\n";
}
foreach ([EXTR_OVERWRITE, EXTR_SKIP, EXTR_PREFIX_SAME, EXTR_PREFIX_ALL, EXTR_PREFIX_INVALID, EXTR_PREFIX_IF_EXISTS, EXTR_IF_EXISTS] as $mode) extractMode($mode);
function refsAndNames($src) {
    $copy = $src;
    extract($src, EXTR_REFS);
    $x = 4;
    $name = 'dynamic';
    $$name = 7;
    echo json_encode(compact(['x', ['dynamic']], 'src', 'copy')), "\n";
    unset($$name);
    var_dump(isset($$name));
}
refsAndNames(['x' => 1]);
