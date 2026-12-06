<?php
echo "loading Circle\n";
class Circle extends Base { function __construct(public float $r = 1) { static::$made++; } function area(): float { return 3 * $this->r * $this->r; } }
