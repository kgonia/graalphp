<?php
// Bootstrap with an open stream handle that freeze should reject.
global $handle;
$handle = fopen('php://memory', 'r+');
fwrite($handle, 'test');
