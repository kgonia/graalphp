<?php
$before = http_response_code();
http_response_code(201);
echo json_encode([$before, http_response_code()]), "\n";
