<?php
function name1(){echo "name\n";return 'f';}function cls(){echo "cls\n";return 123;} try{cls()::{name1()}();}catch(Throwable $e){echo $e->getMessage(),"\n";} $v='NoSuchClass'; try{$v::{name1()}();}catch(Throwable $e){echo $e->getMessage(),"\n";}
