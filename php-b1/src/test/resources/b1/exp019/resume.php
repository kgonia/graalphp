<?php
function reads() {
    return [BOOT_C, BOOT_ARR['x'][1], Boot::K, BootChild::K, Boot::name(), BootChild::name(), get_class(BootChild::make()),
        BootSuit::A->value, BootSuit::DEF->name, BootSuit::B === $GLOBALS['boot_case'] ? 'same' : 'diff',
        $GLOBALS['boot_obj'] instanceof Boot, $GLOBALS['boot_obj'] instanceof BootI, new BootImpl instanceof BootI,
        BootChild::class, get_class($GLOBALS['boot_obj'])];
}
function req() { try { return REQ_C; } catch (Error $e) { return 'undef'; } }
function reqCls() { try { return ReqCls::V; } catch (Error $e) { return $e->getMessage(); } }
echo json_encode(reads()), ' ', req(), ' ', reqCls(), "\n";
define('REQ_C', 'req');
class ReqCls { const V = 'v'; }
$a = BOOT_ARR; $a['x'][] = 3;
echo json_encode(reads()), ' ', req(), ' ', reqCls(), ' ', json_encode(BOOT_ARR), json_encode($a), "\n";
define('BOOT_C', 'again');
echo BOOT_C, "\n";
