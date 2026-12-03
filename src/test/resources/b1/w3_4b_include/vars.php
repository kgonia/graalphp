<?php
// runs in the including scope
$seen = isset($local) ? "sees \$local=$local" : 'no $local';
$local = 'changed by include';
$fromFile = 'set in ' . basename(__FILE__);
return $seen;
