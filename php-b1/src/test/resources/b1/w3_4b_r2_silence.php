<?php
class DD {
    public $n;
    function __construct($n) { $this->n = $n; }
    function __destruct() { echo "dtor {$this->n} sees ", error_reporting(), "\n"; echo $warnInDtor; }
}
function mk($n) { return new DD($n); }
@mk('a');
@mk('c')->n;
echo @mk('d')->n;
$r = @[mk('f'), 1][1];
$q = @(mk('g') ? 1 : 2);
@new DD('i');
echo "after ", error_reporting(), " $r $q\n";
