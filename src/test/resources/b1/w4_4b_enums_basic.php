<?php

interface Colorful {
    public function color(): string;
}

trait Describable {
    public function describe(): string {
        return static::class . '::' . $this->name;
    }
}

#[MyEnumAttr('suits')]
enum Suit implements Colorful {
    use Describable;

    #[MyCaseAttr(1)]
    case Hearts;
    #[MyCaseAttr(2)]
    case Diamonds;
    case Clubs;
    case Spades;

    public const DEFAULT = self::Hearts;
    public const DEFAULT_NAME = self::Hearts->name;

    public function color(): string {
        return match ($this) {
            self::Hearts, self::Diamonds => 'red',
            self::Clubs, self::Spades => 'black',
        };
    }

    public static function first(): self {
        return self::Hearts;
    }
}

enum Status: string implements JsonSerializable {
    case Active = 'active';
    case Pending = 'pending';
    case Archived = 'archived';

    public function jsonSerialize(): mixed {
        return 'status:' . $this->value;
    }
}

enum Code: int {
    case Ok = 200;
    case NotFound = 404;
    case ServerError = 500;
}

// Singleton identity and properties
$h = Suit::Hearts;
var_dump($h === Suit::Hearts, $h === Suit::Diamonds, $h->name);
var_dump(Suit::DEFAULT === Suit::Hearts, Suit::DEFAULT_NAME);
var_dump($h->color(), Suit::Spades->color());
var_dump($h->describe(), Suit::first() === $h);

// Type & existence checks
var_dump($h instanceof Suit, $h instanceof UnitEnum, $h instanceof BackedEnum);
var_dump($h instanceof Colorful, Status::Active instanceof UnitEnum, Status::Active instanceof BackedEnum);
var_dump(enum_exists(Suit::class), enum_exists(Status::class));
var_dump(enum_exists(stdClass::class), enum_exists('NoSuchEnum'));
var_dump(class_exists(Suit::class), interface_exists(UnitEnum::class));
var_dump(interface_exists(BackedEnum::class), get_class($h));
var_dump(class_implements(Suit::class), class_implements(Code::class));
var_dump(get_class_methods(Suit::class), get_class_methods(Code::class));

// cases(), from(), tryFrom()
function testBackedEnums(): void {
    $suits = Suit::cases();
    echo "suits:" . count($suits) . "\n";
    foreach ($suits as $s) {
        $n = $s->name;
        $c = $s->color();
        echo "$n:$c\n";
    }
    var_dump(Status::Active->name);
    var_dump(Status::Active->value);
    $a1 = Status::from('active');
    var_dump($a1 === Status::Active);
    $a2 = Status::tryFrom('pending');
    var_dump($a2 === Status::Pending);
    var_dump(Status::tryFrom('nope'));
    $c1 = Code::from(404);
    var_dump($c1 === Code::NotFound);
    var_dump(Code::tryFrom(999));
    $c2 = Code::from('200');
    var_dump($c2 === Code::Ok);
    var_dump(Status::tryFrom(123));
    echo "done\n";
}
testBackedEnums();
