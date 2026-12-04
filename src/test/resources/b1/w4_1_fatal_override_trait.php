<?php
namespace Lib;

trait Greets
{
    #[\Override]
    public function greet() { return 'hi'; }
}
echo "trait declared\n";
class Greeter implements \Countable
{
    use Greets;
    public function count(): int { return 0; }
}
echo "never printed\n";
