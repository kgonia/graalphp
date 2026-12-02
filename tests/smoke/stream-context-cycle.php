<?php
// A stream context option holding an array that refers to itself: setting it walks the value once (W3-3b Slice 3,
// the shared core's object check), as PHP stores it.
$a = ['x' => 1];
$a['self'] = &$a;
$ctx = stream_context_create(['http' => ['header' => $a]]);
var_dump(is_resource($ctx));
var_dump(stream_context_set_option($ctx, 'http', 'method', 'POST'));
var_dump(array_keys(stream_context_get_options($ctx)['http']));
$b = [[1, 2], 'k' => [3]];
$b['k'][] = &$b;
var_dump(stream_context_set_option($ctx, 'ftp', 'list', $b));
var_dump(count(stream_context_get_options($ctx)));
