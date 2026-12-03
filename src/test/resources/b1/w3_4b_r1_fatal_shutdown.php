<?php
register_shutdown_function(function () { echo "s1 throws\n"; throw new Exception('from shutdown'); });
register_shutdown_function(function () { echo "s2 must not run\n"; });
