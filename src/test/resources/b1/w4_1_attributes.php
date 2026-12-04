<?php
namespace App\Models;

use App\Attributes\Table;
use App\Attributes as Attr;
use function strtoupper;

/**
 * A doc comment beside attributes.
 */
#[Table('users', primary: 'id'), Attr\Fillable(['name', 'email'])]
#[\AllowDynamicProperties]
#[UnknownMarker(PHP_INT_MAX, undefined_constant, Missing::THING, new Missing(1), [1, 'two' => self::LIMIT])]
class User extends Base implements \ArrayAccess, \Countable, \JsonSerializable
{
    use Timestamps;

    /** Limit. */
    #[Attr\Constant(order: 1)]
    final public const LIMIT = 10, OTHER = 'o';

    #[Attr\Column(type: 'string', length: 64)]
    #[Attr\Hidden]
    public $name = 'ann', $email = 'ann@example.com';

    #[\Override]
    protected $table = 'users';

    private array $data = [];

    public function __construct(
        #[\SensitiveParameter] #[Attr\Secret] public string $password = 'pw',
        #[Attr\Injected] protected ?Base $other = null,
    ) {}

    #[\Override]
    public function describe(#[\SensitiveParameter] string $prefix = ''): string
    {
        $up = #[Attr\Pure] static fn(#[Attr\Arg] string $s): string => strtoupper($s);
        $join = #[Attr\Pure] function (#[Attr\Arg] ...$parts) use ($prefix) { return $prefix . implode('/', $parts); };
        return $join($up($this->name), parent::describe(), $this->table);
    }

    #[Attr\Hook]
    public function touched(): string { return 'user touched'; }

    #[\Override]
    public function boot(): string { return 'user boot'; }

    #[\Override, \ReturnTypeWillChange]
    public function offsetExists($offset) { return isset($this->data[$offset]); }
    #[\ReturnTypeWillChange]
    #[\Override]
    public function offsetGet($offset) { return $this->data[$offset] ?? null; }
    #[\Override] #[\ReturnTypeWillChange]
    public function offsetSet($offset, $value) { $this->data[$offset] = $value; }
    #[\ReturnTypeWillChange, \Override]
    public function offsetUnset($offset) { unset($this->data[$offset]); }
    #[\Override]
    public function count(): int { return count($this->data); }
    #[\Override]
    public function jsonSerialize(): mixed { return ['name' => $this->name]; }
    #[\Override]
    public function __toString(): string { return 'User(' . $this->name . ')'; }
}

abstract class Base
{
    protected $table = 'base';
    public function describe(): string { return 'base'; }
}

trait Timestamps
{
    #[Attr\Hook]
    public function stamp(): string { return 'stamp'; }
    abstract public function boot(): string;
    public function touched(): string { return 'trait touched'; }
}

#[Attr\Contract]
interface HasName
{
    #[Attr\Doc('name')]
    public function name(#[Attr\Arg] string $style): string;
}

#[Attr\Contract(version: 2)]
interface HasFullName extends HasName
{
    #[\Override]
    public function name(string $style): string;
}

class Person extends Base implements HasFullName
{
    #[\Override]
    public function name(string $style): string { return $style . ' person'; }
    #[Attr\Hook]
    public function stamp(): string { return 'person stamp'; }
    use Timestamps { touched as protected; }
    #[\Override]
    public function boot(): string { return 'person boot'; }
}

class Failure extends \Exception
{
    #[\Override]
    public function __toString(): string { return 'Failure!'; }
}

class Plain
{
    #[\Override]
    public function __toString(): string { return 'plain'; }
}

#[Attr\Route('/home', methods: ['GET', 'HEAD'])]
function home(#[Attr\Query] string $q = 'x', #[\SensitiveParameter] $token = null): string
{
    return "home $q";
}

$anon = new #[\AllowDynamicProperties] #[Attr\Anonymous] class(3) extends Base {
    public function __construct(#[Attr\Arg] public int $n) {}
    #[\Override]
    public function describe(): string { return 'anon ' . $this->n; }
};

$u = new User();
$u->extra = 'dynamic';
echo $u->extra, "\n";
$u['k'] = 'v';
echo isset($u['k']) ? 'set' : 'unset', ' ', $u['k'], ' ', count($u), "\n";
unset($u['k']);
echo count($u), ' ', json_encode($u), ' ', $u, "\n";
echo $u->describe('> '), "\n";
echo $u->boot(), ' ', $u->touched(), ' ', $u->stamp(), "\n";
echo User::LIMIT, User::OTHER, ' ', $u->password, "\n";
$p = new Person();
echo $p->name('full'), ' ', $p->stamp(), ' ', $p->boot(), "\n";
echo new Failure('x'), ' ', new Plain(), "\n";
echo home(), ' ', home('y'), "\n";
echo $anon->describe(), "\n";
$anon->dyn = 1;
echo $anon->dyn, "\n";
$f = #[Attr\Pure] fn() => #[Attr\Inner] fn() => 'nested';
echo $f()(), "\n";
echo "done\n";
