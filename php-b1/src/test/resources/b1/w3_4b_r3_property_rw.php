<?php
set_error_handler(function ($no, $str) { throw new ErrorException($str); });
function escaping($o) {
    try { $o->undef['k'] .= 'x'; echo "NOT THROWN\n"; }
    catch (Exception $e) { echo 'caught in f: ', $e->getMessage(), "\n"; }
    echo "f continues\n";
    return 'f returned';
}
$o = new stdClass;
try { echo escaping($o), "\n"; } catch (Exception $e) { echo 'ESCAPED f: ', $e->getMessage(), "\n"; }
var_dump($o->undef);
try { $o->next['k'] += 1; } catch (Exception $e) { echo 'caught top: ', $e->getMessage(), "\n"; }
try { $q = $undefLater; } catch (Exception $e) { echo 'next top: ', $e->getMessage(), "\n"; }
var_dump($o->next);
function nextStatement() {
    $o = new stdClass;
    try { $o->f['k']['j'] .= 'x'; } catch (Exception $e) { echo 'nested: ', $e->getMessage(), "\n"; }
    try { $q = $undefLater; } catch (Exception $e) { echo 'next fn: ', $e->getMessage(), "\n"; }
    var_dump($o->f);
}
nextStatement();
class DynamicRW {
    public $counts;
    function run($k, $n) {
        try { $this->undef['k'] .= 'x'; } catch (Exception $e) { echo 'this: ', $e->getMessage(), "\n"; }
        unset($this->counts);
        try { $this->counts[$k] += $n; } catch (Exception $e) { echo 'counts: ', $e->getMessage(), "\n"; }
        var_dump($this->undef, $this->counts);
    }
}
$d = new DynamicRW;
$d->run('k', 2);
try { $d->top['k'] .= 'x'; } catch (Exception $e) { echo 'dynamic top: ', $e->getMessage(), "\n"; }
var_dump($d->top);
try { $o->last['k'] .= 'x'; } catch (Exception $e) { echo 'script end: ', $e->getMessage(), "\n"; }
echo "end\n";
