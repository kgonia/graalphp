<?php
register_shutdown_function(function () { exit('shutdown string'); });
exit(3);
