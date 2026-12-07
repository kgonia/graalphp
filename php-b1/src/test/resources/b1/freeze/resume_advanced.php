<?php
header('Content-Type: text/plain');

global $frozen_date, $frozen_zone, $frozen_mutable_date;
global $typed_obj, $uninit_obj, $readonly_obj;
global $aliased_obj, $greeter, $prefix;
global $shared, $alias_a, $alias_b;

// DateTime objects restored
echo "date=" . $frozen_date->format('Y-m-d H:i:s') . "\n";
echo "zone=" . $frozen_zone->getName() . "\n";
echo "mutable_date=" . $frozen_mutable_date->format('Y-m-d H:i:s') . "\n";

// Mutable DateTime: mutate and verify isolation
$frozen_mutable_date->modify('+1 day');
echo "mutable_after=" . $frozen_mutable_date->format('Y-m-d') . "\n";

// Typed/readonly properties
echo "typed_name=" . $typed_obj->name . "\n";
echo "typed_count=" . $typed_obj->count . "\n";
echo "typed_nullable=" . $typed_obj->nullable . "\n";

// Readonly: cannot write (verify it's still readonly)
$threw = false;
try { $typed_obj->name = 'changed'; } catch (Error $e) { $threw = true; }
echo "readonly_guard=" . ($threw ? 'yes' : 'no') . "\n";

// Uninitialized property: $uninit_obj->uninit should still be uninitialized
echo "uninit_ready=" . $uninit_obj->ready . "\n";
$uninit_threw = false;
try { $_ = $uninit_obj->uninit; } catch (Error $e) { $uninit_threw = true; }
echo "uninit_guard=" . ($uninit_threw ? 'yes' : 'no') . "\n";

// Readonly deferred init
echo "readonly_val=" . $readonly_obj->val . "\n";

// Class alias: AliasedClass objects are OriginalClass instances
echo "alias_class=" . get_class($aliased_obj) . "\n";
echo "alias_tag=" . $aliased_obj->tag . "\n";
echo "alias_instanceof=" . ($aliased_obj instanceof OriginalClass ? 'yes' : 'no') . "\n";

// Closure with statics: static $calls was 1 at freeze, should be 2 now
echo "greet=" . $greeter('World') . "\n";

// Shared references: mutate one, check the other
echo "shared_before=" . $shared . "\n";
$alias_a = 'modified';
echo "shared_after=" . $alias_b . "\n";

// Autoloader registered: spl_autoload_functions should return at least one
$loaders = spl_autoload_functions();
echo "autoloader_count=" . count($loaders) . "\n";

// Error handler: trigger a warning, should be suppressed
$old = error_reporting(E_ALL);
@trigger_error('test', E_USER_WARNING);
error_reporting($old);
echo "error_handler=active\n";
