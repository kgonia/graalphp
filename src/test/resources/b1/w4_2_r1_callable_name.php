<?php
class CallableThing {}
class PromotedHolder { function __construct(public readonly CallableThing $x) {} }
class DeclaredHolder { public readonly CallableThing $x; }
echo get_class((new PromotedHolder(new CallableThing))->x), "\n";
$d = new DeclaredHolder;
echo "ok\n";
