<?php
// password_needs_rehash() of an argon2 hash: php_password_argon2_needs_rehash starts the hash's costs at 0 and
// keeps 0 for each field the hash doesn't spell (or for all of them when the prefix is all there is), so a hash
// missing a field matches a requested 0; out-of-order fields stop the scan as sscanf() does.
var_dump(password_needs_rehash('$argon2id$v=19$m=65536,t=4', PASSWORD_ARGON2ID, ['threads' => 0]));
var_dump(password_needs_rehash('$argon2id$v=19$m=65536,t=4', PASSWORD_ARGON2ID, ['threads' => 1]));
var_dump(password_needs_rehash('$argon2id$v=19$m=65536,t=4', PASSWORD_ARGON2ID, ['memory_cost' => 65536, 'time_cost' => 4, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2id$v=19$t=4,p=1', PASSWORD_ARGON2ID, ['memory_cost' => 0, 'time_cost' => 4, 'threads' => 1]));
var_dump(password_needs_rehash('$argon2id$v=19$t=4,p=1', PASSWORD_ARGON2ID, ['memory_cost' => 0, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2id$v=19$m=65536', PASSWORD_ARGON2ID, ['memory_cost' => 65536, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2id$v=19$', PASSWORD_ARGON2ID, ['memory_cost' => 0, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2id$', PASSWORD_ARGON2ID, ['memory_cost' => 0, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2i$', PASSWORD_ARGON2I, ['memory_cost' => 0, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2i$v=19$m=65536,t=4,p=1$c2FsdA$aGFzaA', PASSWORD_ARGON2I, ['memory_cost' => 65536, 'time_cost' => 4, 'threads' => 1]));
var_dump(password_needs_rehash('$argon2i$m=65536,t=4,p=1$c2FsdA$aGFzaA', PASSWORD_ARGON2I, ['memory_cost' => 65536, 'time_cost' => 4, 'threads' => 1]));
var_dump(password_needs_rehash('$argon2i$m=65536,t=4,p=1$c2FsdA$aGFzaA', PASSWORD_ARGON2I, ['memory_cost' => 0, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2i$v=19$m=65536,p=1,t=4$c2FsdA$aGFzaA', PASSWORD_ARGON2I, ['memory_cost' => 65536, 'time_cost' => 4, 'threads' => 1]));
var_dump(password_needs_rehash('$argon2i$v=19$m=65536,p=1,t=4$c2FsdA$aGFzaA', PASSWORD_ARGON2I, ['memory_cost' => 65536, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2i$v=19$m=x,t=4,p=1', PASSWORD_ARGON2I, ['memory_cost' => 0, 'time_cost' => 4, 'threads' => 1]));
var_dump(password_needs_rehash('$argon2i$v=19$m=x,t=4,p=1', PASSWORD_ARGON2I, ['memory_cost' => 0, 'time_cost' => 0, 'threads' => 0]));
var_dump(password_needs_rehash('$argon2i$v=19$m=65536,t=4,p=1', PASSWORD_ARGON2I));
var_dump(password_needs_rehash('$argon2i$v=19$m=65536,t=4', PASSWORD_ARGON2I));
var_dump(password_get_info('$argon2i$v=19$m=1024,t=2')['options']);
