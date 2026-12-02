<?php
// A constant holds its own reference to a resource: the stream stays open after the temporary is gone.
define('LOG', fopen('php://memory', 'w+'));
var_dump(LOG, get_resource_type(LOG), is_resource(LOG));
fwrite(LOG, "kept");
rewind(LOG);
var_dump(fread(LOG, 10));
$copy = LOG;
var_dump(fclose($copy), get_resource_type(LOG), gettype(LOG), is_resource(LOG));
echo "done\n";
