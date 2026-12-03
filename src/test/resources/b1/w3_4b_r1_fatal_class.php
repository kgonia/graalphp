<?php
class Res { function __destruct() { echo "must not destruct\n"; } }
function make() { $local=new Res; class Repeated {} echo "declared\n"; }
$global=new Res; make(); make();
