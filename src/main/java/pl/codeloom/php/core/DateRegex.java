package pl.codeloom.php.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A scanner with re2c's semantics for timelib's parse_date.re: named definitions and an ordered list of rules in
 * re2c's own notation ("..." a string, '...' a case-insensitive one, [...] a byte class with \t and octal escapes,
 * ? * + {n} {n,m}, |, parentheses), compiled as re2c compiles them: one Thompson NFA over bytes, then its subset
 * construction into a DFA whose states know the first rule they accept. {@link #match} finds what re2c's scanner
 * finds: the longest match at a position, the earliest rule among equally long ones. Immutable once built.
 */
final class DateRegex {
    private static final int CHAR = 0, SPLIT = 1, EPS = 2, ACCEPT = 3;
    private static final int NONE = Integer.MAX_VALUE;

    /** A byte's equivalence class (bytes no rule tells apart share one). */
    private final int[] byteClass;
    private final int classes;
    /** next[state * classes + class]: the DFA's transitions, -1 for none (state 0 is the start). */
    private final int[] next;
    /** The first rule a DFA state accepts, or NONE. */
    private final int[] accept;

    private DateRegex(int[] byteClass, int classes, int[] next, int[] accept) {
        this.byteClass = byteClass;
        this.classes = classes;
        this.next = next;
        this.accept = accept;
    }

    int states() {
        return accept.length;
    }

    /**
     * The longest match of any rule at pos in text up to limit: the rule's index in the high half and the length in
     * the low half, or -1 when no rule matches.
     */
    long match(byte[] text, int pos, int limit) {
        long result = -1;
        int state = 0;
        for (int k = pos; k < limit; k++) {
            state = next[state * classes + byteClass[text[k] & 0xff]];
            if (state < 0) {
                break;
            }
            if (accept[state] != NONE) {
                result = (long) accept[state] << 32 | (k + 1 - pos);
            }
        }
        return result;
    }

    // ------------------------------------------------------------------ the notation

    /** A parsed expression: a byte set, a sequence, alternatives, a repetition or a definition's name. */
    private sealed interface Node permits Chars, Seq, Alt, Rep, Ref {
    }

    private record Chars(long[] set) implements Node {
    }

    private record Seq(List<Node> items) implements Node {
    }

    private record Alt(List<Node> items) implements Node {
    }

    private record Rep(Node item, int min, int max) implements Node {
    }

    private record Ref(String name) implements Node {
    }

    /** Parses re2c's notation. */
    private static final class Parser {
        private final String src;
        private int at;

        Parser(String src) {
            this.src = src;
        }

        private void skip() {
            while (at < src.length() && Character.isWhitespace(src.charAt(at))) {
                at++;
            }
        }

        private boolean peek(char c) {
            skip();
            return at < src.length() && src.charAt(at) == c;
        }

        Node expr() {
            List<Node> alternatives = new ArrayList<>();
            alternatives.add(term());
            while (peek('|')) {
                at++;
                alternatives.add(term());
            }
            return alternatives.size() == 1 ? alternatives.get(0) : new Alt(alternatives);
        }

        private Node term() {
            List<Node> items = new ArrayList<>();
            while (true) {
                skip();
                if (at >= src.length() || "|);".indexOf(src.charAt(at)) >= 0) {
                    break;
                }
                items.add(factor());
            }
            return items.size() == 1 ? items.get(0) : new Seq(items);
        }

        private Node factor() {
            Node node = atom();
            while (true) {
                if (at < src.length() && src.charAt(at) == '?') {
                    at++;
                    node = new Rep(node, 0, 1);
                } else if (at < src.length() && src.charAt(at) == '*') {
                    at++;
                    node = new Rep(node, 0, -1);
                } else if (at < src.length() && src.charAt(at) == '+') {
                    at++;
                    node = new Rep(node, 1, -1);
                } else if (at < src.length() && src.charAt(at) == '{') {
                    int close = src.indexOf('}', at);
                    String[] bounds = src.substring(at + 1, close).split(",");
                    int min = Integer.parseInt(bounds[0]);
                    int max = bounds.length == 1 ? min : Integer.parseInt(bounds[1]);
                    at = close + 1;
                    node = new Rep(node, min, max);
                } else {
                    return node;
                }
            }
        }

        private Node atom() {
            char c = src.charAt(at);
            if (c == '"' || c == '\'') {
                at++;
                List<Node> chars = new ArrayList<>();
                while (src.charAt(at) != c) {
                    int b = escaped();
                    long[] set = new long[4];
                    add(set, b);
                    if (c == '\'' && b < 128 && Character.isLetter(b)) {
                        add(set, Character.toLowerCase(b));
                        add(set, Character.toUpperCase(b));
                    }
                    chars.add(new Chars(set));
                }
                at++;
                return chars.size() == 1 ? chars.get(0) : new Seq(chars);
            }
            if (c == '[') {
                at++;
                long[] set = new long[4];
                while (src.charAt(at) != ']') {
                    int from = escaped();
                    if (src.charAt(at) == '-' && src.charAt(at + 1) != ']') {
                        at++;
                        int to = escaped();
                        for (int b = from; b <= to; b++) {
                            add(set, b);
                        }
                    } else {
                        add(set, from);
                    }
                }
                at++;
                return new Chars(set);
            }
            if (c == '(') {
                at++;
                Node inner = expr();
                skip();
                at++;
                return inner;
            }
            int begin = at;
            while (at < src.length() && (Character.isLetterOrDigit(src.charAt(at)) || src.charAt(at) == '_')) {
                at++;
            }
            if (begin == at) {
                throw new IllegalStateException("bad pattern at " + at + ": " + src);
            }
            return new Ref(src.substring(begin, at));
        }

        /** One byte of a string or class: \t, \n, \\, \", \', \], \-, or \ooo octal. */
        private int escaped() {
            char c = src.charAt(at++);
            if (c != '\\') {
                return c;
            }
            char e = src.charAt(at++);
            return switch (e) {
                case 't' -> '\t';
                case 'n' -> '\n';
                case '0', '1', '2', '3' -> {
                    int value = (e - '0') * 64 + (src.charAt(at) - '0') * 8 + (src.charAt(at + 1) - '0');
                    at += 2;
                    yield value;
                }
                default -> e;
            };
        }

        private static void add(long[] set, int b) {
            set[b >> 6] |= 1L << (b & 63);
        }
    }

    // ------------------------------------------------------------------ compilation

    /** Builds the NFA: definitions ("name = expr;" each) and the rules in priority order. */
    static final class Builder {
        private final List<Integer> kind = new ArrayList<>();
        private final List<Integer> out1 = new ArrayList<>();
        private final List<Integer> out2 = new ArrayList<>();
        private final List<long[]> sets = new ArrayList<>();
        private final Map<String, Node> definitions = new HashMap<>();
        private final List<Node> rules = new ArrayList<>();

        Builder define(String text) {
            for (String definition : text.split(";")) {
                int eq = definition.indexOf('=');
                if (eq < 0) {
                    continue;
                }
                definitions.put(definition.substring(0, eq).trim(), new Parser(definition.substring(eq + 1)).expr());
            }
            return this;
        }

        Builder rule(String expression) {
            rules.add(new Parser(expression).expr());
            return this;
        }

        private int state(int k, int a, int b, long[] set) {
            kind.add(k);
            out1.add(a);
            out2.add(b);
            sets.add(set);
            return kind.size() - 1;
        }

        private void patch(int eps, int target) {
            out1.set(eps, target);
        }

        /** Compiles a node into {start, end}; end is an EPS state still to be pointed somewhere. */
        private int[] compile(Node node) {
            switch (node) {
                case Chars c -> {
                    int end = state(EPS, -1, -1, null);
                    return new int[] {state(CHAR, end, -1, c.set()), end};
                }
                case Seq s -> {
                    int[] first = compile(s.items().get(0));
                    int end = first[1];
                    for (int i = 1; i < s.items().size(); i++) {
                        int[] next = compile(s.items().get(i));
                        patch(end, next[0]);
                        end = next[1];
                    }
                    return new int[] {first[0], end};
                }
                case Alt a -> {
                    int end = state(EPS, -1, -1, null);
                    int[] last = compile(a.items().get(a.items().size() - 1));
                    patch(last[1], end);
                    int entry = last[0];
                    for (int i = a.items().size() - 2; i >= 0; i--) {
                        int[] option = compile(a.items().get(i));
                        patch(option[1], end);
                        entry = state(SPLIT, option[0], entry, null);
                    }
                    return new int[] {entry, end};
                }
                case Rep r -> {
                    int entry = state(EPS, -1, -1, null);
                    int end = entry;
                    for (int i = 0; i < r.min(); i++) {
                        int[] copy = compile(r.item());
                        patch(end, copy[0]);
                        end = copy[1];
                    }
                    if (r.max() < 0) {
                        int[] loop = compile(r.item());
                        int after = state(EPS, -1, -1, null);
                        int split = state(SPLIT, loop[0], after, null);
                        patch(end, split);
                        patch(loop[1], split);
                        end = after;
                    } else {
                        for (int i = r.min(); i < r.max(); i++) {
                            int[] copy = compile(r.item());
                            int after = state(EPS, -1, -1, null);
                            int split = state(SPLIT, copy[0], after, null);
                            patch(end, split);
                            patch(copy[1], after);
                            end = after;
                        }
                    }
                    return new int[] {entry, end};
                }
                case Ref ref -> {
                    Node definition = definitions.get(ref.name());
                    if (definition == null) {
                        throw new IllegalStateException("undefined " + ref.name());
                    }
                    return compile(definition);
                }
            }
        }

        DateRegex build() {
            int entry = state(EPS, -1, -1, null);
            int chain = entry;
            for (int r = 0; r < rules.size(); r++) {
                int[] fragment = compile(rules.get(r));
                patch(fragment[1], state(ACCEPT, -1, r, null));
                int after = state(EPS, -1, -1, null);
                int split = state(SPLIT, fragment[0], after, null);
                patch(chain, split);
                chain = after;
            }
            patch(chain, state(ACCEPT, -1, NONE, null));
            return new Subsets(this).build(entry);
        }
    }

    /** The subset construction of a builder's NFA into the scanner's DFA. */
    private static final class Subsets {
        private final int[] kind;
        private final int[] out1;
        private final int[] out2;
        private final long[][] sets;
        private final int[] mark;
        private final int[] list;
        private int generation;

        Subsets(Builder b) {
            int n = b.kind.size();
            kind = new int[n];
            out1 = new int[n];
            out2 = new int[n];
            sets = new long[n][];
            for (int i = 0; i < n; i++) {
                kind[i] = b.kind.get(i);
                out1[i] = b.out1.get(i);
                out2[i] = b.out2.get(i);
                sets[i] = b.sets.get(i);
            }
            if (n > Character.MAX_VALUE) {
                throw new IllegalStateException(n + " NFA states");
            }
            mark = new int[n];
            list = new int[n];
        }

        /** Adds a state's epsilon closure's CHAR states to list; an ACCEPT state's rule lowers best[0]. */
        private int closure(int state, int count, int[] best) {
            int s = state;
            while (true) {
                if (mark[s] == generation) {
                    return count;
                }
                mark[s] = generation;
                switch (kind[s]) {
                    case CHAR -> {
                        list[count++] = s;
                        return count;
                    }
                    case ACCEPT -> {
                        best[0] = Math.min(best[0], out2[s]);
                        return count;
                    }
                    case SPLIT -> {
                        count = closure(out1[s], count, best);
                        s = out2[s];
                    }
                    default -> s = out1[s];
                }
            }
        }

        private static boolean contains(long[] set, int b) {
            return (set[b >> 6] & 1L << (b & 63)) != 0;
        }

        /** Bytes no CHAR state's set tells apart share a class; representatives[class] is one of its bytes. */
        private int[] byteClasses(List<Integer> representatives) {
            List<long[]> distinct = new ArrayList<>();
            for (long[] set : sets) {
                if (set != null && distinct.stream().noneMatch(d -> Arrays.equals(d, set))) {
                    distinct.add(set);
                }
            }
            int[] byteClass = new int[256];
            Map<String, Integer> bySignature = new HashMap<>();
            for (int b = 0; b < 256; b++) {
                StringBuilder signature = new StringBuilder(distinct.size());
                for (long[] set : distinct) {
                    signature.append(contains(set, b) ? '1' : '0');
                }
                Integer id = bySignature.get(signature.toString());
                if (id == null) {
                    id = representatives.size();
                    bySignature.put(signature.toString(), id);
                    representatives.add(b);
                }
                byteClass[b] = id;
            }
            return byteClass;
        }

        private static String key(int[] states, int count, int accepted) {
            char[] key = new char[count + 2];
            for (int i = 0; i < count; i++) {
                key[i] = (char) states[i];
            }
            key[count] = (char) (accepted >>> 16);
            key[count + 1] = (char) accepted;
            return new String(key);
        }

        DateRegex build(int entry) {
            List<Integer> representatives = new ArrayList<>();
            int[] byteClass = byteClasses(representatives);
            int classes = representatives.size();
            Map<String, Integer> ids = new HashMap<>();
            List<int[]> states = new ArrayList<>();
            List<Integer> accepts = new ArrayList<>();
            int[] best = {NONE};
            generation++;
            int count = closure(entry, 0, best);
            int[] start = Arrays.copyOf(list, count);
            Arrays.sort(start);
            states.add(start);
            accepts.add(NONE);
            ids.put(key(start, start.length, NONE), 0);
            List<int[]> rows = new ArrayList<>();
            for (int id = 0; id < states.size(); id++) {
                int[] set = states.get(id);
                int[] row = new int[classes];
                for (int c = 0; c < classes; c++) {
                    int b = representatives.get(c);
                    generation++;
                    best[0] = NONE;
                    count = 0;
                    for (int s : set) {
                        if (contains(sets[s], b)) {
                            count = closure(out1[s], count, best);
                        }
                    }
                    if (count == 0 && best[0] == NONE) {
                        row[c] = -1;
                        continue;
                    }
                    Arrays.sort(list, 0, count);
                    String key = key(list, count, best[0]);
                    Integer target = ids.get(key);
                    if (target == null) {
                        target = states.size();
                        ids.put(key, target);
                        states.add(Arrays.copyOf(list, count));
                        accepts.add(best[0]);
                    }
                    row[c] = target;
                }
                rows.add(row);
            }
            int[] next = new int[rows.size() * classes];
            int[] accept = new int[rows.size()];
            for (int id = 0; id < rows.size(); id++) {
                System.arraycopy(rows.get(id), 0, next, id * classes, classes);
                accept[id] = accepts.get(id);
            }
            return new DateRegex(byteClass, classes, next, accept);
        }
    }
}
