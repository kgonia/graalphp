<?php
header_remove('X-Powered-By');
header('X-A: 1');
header('X-A: 2', false);
header('X-B: gone');
header('X-C: old');
header('x-c: new');
header_remove('x-b');
header('Content-Type: text/plain');
echo json_encode(headers_list()), "\n";
