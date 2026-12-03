<?php
class Declared { public int $typed; }
set_error_handler(function ($no, $str) { throw new ErrorException($str); });
try { $u++; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump($u);
unset($u);
try { $u .= 'x'; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump($u);
unset($u);
try { $u += 2; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump($u);
$o = new Declared;
try { $o->undefProp++; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump(property_exists($o, 'undefProp')); var_dump($o->undefProp);
try { $o->typed = $undef; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump(isset($o->typed));
function compounds() {
    try { $u++; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump($u);
    unset($u);
    try { $u .= 'x'; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump($u);
    unset($u);
    try { $u += 2; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump($u);
    $o = new Declared;
    try { $o->undefProp++; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump(property_exists($o, 'undefProp')); var_dump($o->undefProp);
    try { $o->typed = $undef; } catch (Throwable $e) { echo get_class($e), ': ', $e->getMessage(), "\n"; } var_dump(isset($o->typed));
}
compounds();
function compoundValues() {
    try { echo ($v += 2), 'must not print'; } catch (Throwable $e) { echo 'value: ', $e->getMessage(), "\n"; } var_dump($v);
    try { echo ++$w, 'must not print'; } catch (Throwable $e) { echo 'prefix: ', $e->getMessage(), "\n"; } var_dump($w);
}
compoundValues();
try { echo ($v += 2), 'must not print'; } catch (Throwable $e) { echo 'value: ', $e->getMessage(), "\n"; } var_dump($v);
try { echo ++$w, 'must not print'; } catch (Throwable $e) { echo 'prefix: ', $e->getMessage(), "\n"; } var_dump($w);
restore_error_handler();
