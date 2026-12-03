<?php try { var_dump(isset($this)); return $this->x; } catch (Error $e) { return get_class($e).': '.$e->getMessage(); }
