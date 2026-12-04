<?php
class UserCustomDate implements DateTimeInterface {
    public function format(string $format): string { return ''; }
    public function getTimezone(): DateTimeZone|false { return false; }
    public function getOffset(): int { return 0; }
    public function getTimestamp(): int { return 0; }
    public function getMicrosecond(): int { return 0; }
    public function diff(DateTimeInterface $targetObject, bool $absolute = false): DateInterval { return new DateInterval('PT0S'); }
    public function __wakeup(): void {}
    public function __serialize(): array { return []; }
    public function __unserialize(array $data): void {}
}
