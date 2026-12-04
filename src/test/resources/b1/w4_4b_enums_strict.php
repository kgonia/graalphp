<?php
declare(strict_types=1);

enum Code: int {
    case Ok = 200;
    case Created = 201;

    public function __invoke(string $msg): string {
        return $this->name . ':' . $this->value . ':' . $msg;
    }

    public function __call(string $name, array $args): string {
        return "call:$name:" . implode(',', $args);
    }

    public static function __callStatic(string $name, array $args): string {
        return "static:$name:" . implode(',', $args);
    }
}

enum Status: string {
    case Active = '1';
}

var_dump(Code::Ok === Code::from(200));
var_dump(Status::Active === Status::from('1'));
var_dump((Code::Ok)('done'));
var_dump(Code::Created->ping('a', 'b'));
var_dump(Code::hello('x'));

foreach ([
    fn() => Code::from('200'),
    fn() => Code::tryFrom('200'),
    fn() => Status::from(1),
    fn() => Status::tryFrom(1),
] as $i => $fn) {
    try {
        $fn();
        echo "strict $i: ok\n";
    } catch (Throwable $e) {
        echo "strict $i: " . get_class($e) . ": " . $e->getMessage() . "\n";
    }
}
