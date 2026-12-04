<?php

function topFunc(): array {
    $cl = function (): array {
        return [__CLASS__, __METHOD__, __FUNCTION__, __TRAIT__];
    };
    $af = fn(): array => [__CLASS__, __METHOD__, __FUNCTION__, __TRAIT__];
    return [$cl(), $af()];
}

trait LogTrait {
    public function traitClosures(): array {
        $cl = function (): array {
            return [__CLASS__, __METHOD__, __FUNCTION__, __TRAIT__];
        };
        $af = fn(): array => [__CLASS__, __METHOD__, __FUNCTION__, __TRAIT__];
        return [$cl(), $af()];
    }
}

class Alpha {
    use LogTrait;

    public function methodClosures(): array {
        $cl = function (): array {
            $nested = function (): array {
                return [__CLASS__, __METHOD__, __FUNCTION__];
            };
            return [__CLASS__, __METHOD__, __FUNCTION__, $nested()];
        };
        $af = fn(): array => [__CLASS__, __METHOD__, __FUNCTION__];
        return [$cl(), $af()];
    }

    public static function staticClosure(): array {
        $cl = static function (): array {
            return [__CLASS__, __METHOD__, __FUNCTION__];
        };
        return $cl();
    }

    public function makeRebindable(): Closure {
        return function (): array {
            return [__CLASS__, __METHOD__, static::class];
        };
    }
}

class Beta {
    use LogTrait;
}

class SubAlpha extends Alpha {
}

var_dump(topFunc());
$a = new Alpha();
var_dump($a->methodClosures());
var_dump(Alpha::staticClosure());
var_dump($a->traitClosures());
var_dump((new Beta())->traitClosures());

// Inherited method returning closure: __CLASS__ stays Alpha while static::class is SubAlpha
$sub = new SubAlpha();
$inherited = $sub->makeRebindable();
var_dump($inherited());
