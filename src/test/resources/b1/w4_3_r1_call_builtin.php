<?php
function probe($fn){try{var_dump($fn());}catch(Throwable $e){echo get_class($e)," ",$e->getMessage(),"\n";}}
probe(fn()=>array_merge(...['foo'=>[1],'bar'=>[2]]));probe(fn()=>strlen(...['string'=>'abc']));probe(fn()=>array_keys(...['strict'=>true,'array'=>[2,3]]));probe(fn()=>sprintf(...['format'=>'%s','foo'=>'x']));
