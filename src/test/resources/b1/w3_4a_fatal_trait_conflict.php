<?php
echo "a
";
trait T1 { function m() {} } trait T2 { function m() {} }
class G { use T1, T2; }
