<?php
class D {function __construct(public $id){}function __destruct(){echo "~$this->id\n";}}
function run(...$args){foreach($args as $k=>$v){echo "key $k\n";}}
try{run(...['k'=>new D(1)],...['k'=>new D(2)]);}catch(Throwable $e){echo $e->getMessage(),"\n";}echo "end\n";
