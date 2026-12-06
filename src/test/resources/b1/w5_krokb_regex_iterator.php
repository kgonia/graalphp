<?php
// RegexIterator / RecursiveRegexIterator (ext/spl spl_iterators.c), as WordPress's _get_block_templates_paths uses it
$a = new ArrayIterator(['apple.html' => 'a.html', 'b' => 'b.txt', 'c' => 'C.HTML', 'd' => ['x.html'], 'e' => 7, 'f' => 'zz.html.bak']);
function show($label, $it) {
    echo $label, ":";
    foreach ($it as $k => $v) echo " ", var_export($k, true), "=>", json_encode($v);
    echo "\n";
}
show("match", new RegexIterator($a, '/^.+\.html$/i'));
show("get_match", new RegexIterator($a, '/^(.+)\.(html)$/i', RegexIterator::GET_MATCH));
show("recursive get_match", new RegexIterator($a, '/^.+\.html$/i', RecursiveRegexIterator::GET_MATCH));
show("all_matches", new RegexIterator($a, '/([a-z])/', RegexIterator::ALL_MATCHES));
show("all_matches set order", new RegexIterator($a, '/([a-z])/', RegexIterator::ALL_MATCHES, 0, PREG_SET_ORDER));
show("split", new RegexIterator($a, '/\./', RegexIterator::SPLIT));
show("split delim", new RegexIterator($a, '/(\.)/', RegexIterator::SPLIT, 0, PREG_SPLIT_DELIM_CAPTURE));
$r = new RegexIterator($a, '/\.html/i', RegexIterator::REPLACE);
$r->replacement = '.htm';
show("replace", $r);
$r = new RegexIterator($a, '/^(\w)/', RegexIterator::REPLACE, RegexIterator::USE_KEY);
$r->replacement = '[$1]';
show("replace key", $r);
show("use_key", new RegexIterator($a, '/^[a-c]/', RegexIterator::MATCH, RegexIterator::USE_KEY));
show("invert", new RegexIterator($a, '/html/i', RegexIterator::MATCH, RegexIterator::INVERT_MATCH));
$r = new RegexIterator($a, '/x/');
var_dump($r->getMode(), $r->getFlags(), $r->getPregFlags(), $r->getRegex(), $r->replacement);
$r->setMode(RegexIterator::GET_MATCH); $r->setFlags(RegexIterator::USE_KEY); $r->setPregFlags(PREG_OFFSET_CAPTURE);
var_dump($r->getMode(), $r->getFlags(), $r->getPregFlags());
show("set", $r);
var_dump((new RegexIterator($a, '/x/', 0, 0, 0))->getPregFlags());
try { $r->setMode(9); } catch (ValueError $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { new RegexIterator($a, '/x/', 5); } catch (ValueError $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
try { new RegexIterator($a, '/x'); } catch (InvalidArgumentException $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
var_dump(preg_last_error());
try { new RegexIterator([1], '/x/'); } catch (TypeError $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
var_dump(RegexIterator::USE_KEY, RegexIterator::INVERT_MATCH, RegexIterator::MATCH, RegexIterator::GET_MATCH,
    RegexIterator::ALL_MATCHES, RegexIterator::SPLIT, RegexIterator::REPLACE, RecursiveRegexIterator::GET_MATCH);
var_dump(new RegexIterator($a, '/x/') instanceof FilterIterator, get_parent_class('RecursiveRegexIterator'),
    in_array('RecursiveIterator', class_implements('RecursiveRegexIterator')));
$tree = new RecursiveArrayIterator(['a.html', 'sub' => ['b.html', 'c.txt', 'deep' => ['d.html']], 'e.txt']);
$rr = new RecursiveRegexIterator($tree, '/\.html$/');
foreach (new RecursiveIteratorIterator($rr) as $k => $v) echo "rec ", $k, " ", $v, "\n";
$rr->rewind();
var_dump($rr->hasChildren());
foreach ($rr as $k => $v) { echo "top ", $k, " ", json_encode($v), " ", var_export($rr->hasChildren(), true), "\n"; }
$c = new RecursiveRegexIterator(new RecursiveArrayIterator([['q.html']]), '/html/', RegexIterator::GET_MATCH);
$c->rewind();
var_dump(get_class($c->getChildren()), $c->getChildren()->getMode(), $c->getChildren()->getPregFlags());
try { new RecursiveRegexIterator($a, '/x/'); } catch (TypeError $e) { echo get_class($e), ": ", $e->getMessage(), "\n"; }
