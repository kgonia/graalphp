<?php
class Model { public $table; protected static $connection; private $secret; }
class Post extends Model
{
    #[\Override] public $table = 'posts';
    #[\Override] public static $connection = 'mysql';
}
echo "inherited properties count\n";
class Comment extends Model
{
    public function __construct(
        #[\Override] public $table = 'comments',
        #[\Override] public $secret = 'x',
    ) {}
}
