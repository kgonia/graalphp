<?php
ob_start(function ($x) { exit(29); }); echo 'discarded';
register_shutdown_function(function () { ob_end_flush(); echo 'must not continue'; });
