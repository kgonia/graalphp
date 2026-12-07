<?php
// PHP 8.5 #[\DelayedTargetValidation]: a wrong target or a validator's error waits for newInstance(); the
// attribute then does nothing where it does not apply. #[\Deprecated] traits and hooks, #[\NoDiscard].

#[DelayedTargetValidation]
#[NoDiscard]
#[AllowDynamicProperties]
class Demo {
    #[DelayedTargetValidation]
    #[Attribute]
    public const FOO = 'BAR';

    public string $hooked {
        #[DelayedTargetValidation]
        #[NoDiscard]
        get => $this->hooked;
        #[Deprecated("use something else", since: "1.1")]
        set => $value;
    }

    #[DelayedTargetValidation]
    #[Deprecated]
    public $plain = 1;

    #[NoDiscard("keep it")]
    public function compute(): int { return 42; }
}

#[DelayedTargetValidation]
#[Deprecated]
interface Contract {}

#[Deprecated(since: "2.0")]
trait OldTrait {}

class UsesOld { use OldTrait; }

#[DelayedTargetValidation]
#[AllowDynamicProperties]
enum Suit { case Hearts; }

$d = new Demo();
$d->hooked = 'x';
echo $d->hooked, "\n";
$d->compute();
$kept = $d->compute();
(void) $d->compute();
$d->dynamic = true;
var_dump($d->dynamic, Demo::FOO);

function attempt(Reflector $r, int $i): void {
    $a = $r->getAttributes()[$i];
    try {
        $a->newInstance();
        echo $a->getName(), ": ok\n";
    } catch (Error $e) {
        echo $a->getName(), ": ", $e->getMessage(), "\n";
    }
}
attempt(new ReflectionClass(Demo::class), 1);
attempt(new ReflectionClass(Demo::class), 2);
attempt(new ReflectionClassConstant(Demo::class, 'FOO'), 1);
attempt(new ReflectionProperty(Demo::class, 'plain'), 1);
attempt(new ReflectionClass(Contract::class), 1);
attempt(new ReflectionClass(Suit::class), 1);
attempt(new ReflectionClass(OldTrait::class), 0);

$deprecated = (new ReflectionClass(OldTrait::class))->getAttributes()[0]->newInstance();
var_dump($deprecated->message, $deprecated->since);
try { $deprecated->since = '3.0'; } catch (Error $e) { echo $e->getMessage(), "\n"; }
echo substr((string) new ReflectionClass(Suit::class), 0, 40), "\n";
