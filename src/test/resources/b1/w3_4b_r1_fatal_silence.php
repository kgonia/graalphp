<?php
function er() { return error_reporting(); }
function boom() { throw new Exception('boom'); }
register_shutdown_function(function () { echo 'shutdown ', er(), "\n"; echo $shown; });
@boom();
