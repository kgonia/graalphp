<?php
register_shutdown_function(function () { echo "shutdown call\n"; exit(); });
exit(3);
