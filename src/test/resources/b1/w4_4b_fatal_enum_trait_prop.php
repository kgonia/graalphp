<?php
trait T { public int $x = 1; }
enum E { use T; case A; }
