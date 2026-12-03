<?php
register_shutdown_function(function () { echo "shutdown bare\n"; exit; });
exit(3);
