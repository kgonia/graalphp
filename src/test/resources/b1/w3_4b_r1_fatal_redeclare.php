<?php
class Res { function __construct(public $n) {} function __destruct() { echo "close {$this->n}\n"; } }
function declare_twice() { $r=new Res('local'); function dup() {} echo "declared\n"; }
register_shutdown_function(function () { echo "shutdown\n"; });
$g=new Res('global'); declare_twice(); declare_twice();
