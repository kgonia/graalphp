<?php
class A{function f($x){echo "$x\n";}}function recv(){echo "recv\n";return new A;}function name1(){echo "name\n";return 'f';}function g(){recv()->{name1()}(yield 'arg');} $g=g();echo $g->current(),"\n";$g->send('sent');
