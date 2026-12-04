<?php
class A{function f(){echo "A\n";}}class B{function f(){echo "B\n";}}function name1(&$o){$o=new B;return "f";}$o=new A;$o->{name1($o)}();
