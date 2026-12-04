package pl.codeloom.php.core.xml;

import pl.codeloom.php.core.xml.XPathAst.Binary;
import pl.codeloom.php.core.xml.XPathAst.Call;
import pl.codeloom.php.core.xml.XPathAst.Expr;
import pl.codeloom.php.core.xml.XPathAst.Filter;
import pl.codeloom.php.core.xml.XPathAst.Neg;
import pl.codeloom.php.core.xml.XPathAst.NumLit;
import pl.codeloom.php.core.xml.XPathAst.PathExpr;
import pl.codeloom.php.core.xml.XPathAst.Step;
import pl.codeloom.php.core.xml.XPathAst.StrLit;
import pl.codeloom.php.core.xml.XPathAst.VarRef;

import java.util.ArrayList;
import java.util.List;

/**
 * Scannerless recursive-descent parser for the full XPath 1.0 grammar (the way libxml2's xpath.c compiles it, so the
 * operator-name / {@code *} / function-versus-node-type ambiguities resolve by position). Syntax errors are
 * {@link XPathError}s carrying libxml2's codes: 1207 invalid expression, 1206 invalid predicate (an expression was
 * read but no {@code ]} follows), 1202 unfinished literal.
 */
final class XPathParser {
    private final String s;
    private int p;

    private XPathParser(String source) {
        this.s = source;
    }

    /** Parses a complete expression. */
    static Expr parse(String source) {
        XPathParser parser = new XPathParser(streamingLeniency(source));
        Expr e = parser.parseOr();
        parser.skipBlanks();
        if (parser.p < parser.s.length()) {
            throw new XPathError(XPathError.EXPR_ERROR);
        }
        return e;
    }

    /**
     * libxml2 first tries its streaming pattern compiler on expressions without {@code [ ( @ :} and only falls back to the
     * real XPath compiler when that fails; the pattern compiler tolerates a trailing {@code |} ("a |") and more than two
     * leading slashes ("///a" is "//a"). Oracle-verified; everything else goes through the regular grammar.
     */
    private static String streamingLeniency(String source) {
        if (source.indexOf('[') >= 0 || source.indexOf('(') >= 0 || source.indexOf('@') >= 0 || source.indexOf(':') >= 0) {
            return source;
        }
        String s = source.strip();
        // only pure location-path unions qualify: every |-separated branch is one blank-free path
        if (s.length() > 1 && s.charAt(s.length() - 1) == '|') {
            String head = s.substring(0, s.length() - 1);
            boolean pattern = true;
            for (String branch : head.split("\\|", -1)) {
                if (!branch.strip().matches("[A-Za-z_*./][A-Za-z0-9_.\\-*/]*")) {
                    pattern = false;
                    break;
                }
            }
            if (pattern) {
                s = head;
            }
        }
        int slashes = 0;
        while (slashes < s.length() && s.charAt(slashes) == '/') {
            slashes++;
        }
        if (slashes > 2 && slashes < s.length() && s.substring(slashes).matches("(?s)[A-Za-z_*.].*")) {
            s = "//" + s.substring(slashes);
        }        return s;
    }
    // ---------------------------------------------------------------- lexical helpers

    private boolean atEnd() {
        return p >= s.length();
    }

    private char cur() {
        return p < s.length() ? s.charAt(p) : '\0';
    }

    private char at(int i) {
        return i < s.length() ? s.charAt(i) : '\0';
    }

    private void skipBlanks() {
        while (p < s.length()) {
            char c = s.charAt(p);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                p++;
            } else {
                break;
            }
        }
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean ncStart(char c) {
        return c != ':' && JavaXmlParser.isNameStart(c);
    }

    private static boolean ncChar(char c) {
        return c != ':' && JavaXmlParser.isNameChar(c);
    }

    /** End index of the NCName starting at i, or -1. */
    private int ncEnd(int i) {
        if (i >= s.length() || !ncStart(s.charAt(i))) {
            return -1;
        }
        int q = i + 1;
        while (q < s.length() && ncChar(s.charAt(q))) {
            q++;
        }
        return q;
    }

    /** End index of the QName ({@code NCName} or {@code NCName:NCName}) starting at i, or -1. */
    private int qnameEnd(int i) {
        int q = ncEnd(i);
        if (q < 0) {
            return -1;
        }
        if (at(q) == ':' && at(q + 1) != ':') {
            int r = ncEnd(q + 1);
            if (r > 0) {
                return r;
            }
        }
        return q;
    }

    private int skipBlanksFrom(int i) {
        int q = i;
        while (q < s.length()) {
            char c = s.charAt(q);
            if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                q++;
            } else {
                break;
            }
        }
        return q;
    }

    private static boolean isNodeType(String name) {
        return name.equals("node") || name.equals("text") || name.equals("comment")
                || name.equals("processing-instruction");
    }

    private boolean matchWord(String w) {
        skipBlanks();
        if (s.startsWith(w, p)) {
            p += w.length();
            return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- operators

    private Expr parseOr() {
        Expr l = parseAnd();
        while (matchWord("or")) {
            l = new Binary(XPathAst.OP_OR, l, parseAnd());
        }
        return l;
    }

    private Expr parseAnd() {
        Expr l = parseEquality();
        while (matchWord("and")) {
            l = new Binary(XPathAst.OP_AND, l, parseEquality());
        }
        return l;
    }

    private Expr parseEquality() {
        Expr l = parseRelational();
        while (true) {
            skipBlanks();
            if (cur() == '=') {
                p++;
                l = new Binary(XPathAst.OP_EQ, l, parseRelational());
            } else if (cur() == '!' && at(p + 1) == '=') {
                p += 2;
                l = new Binary(XPathAst.OP_NE, l, parseRelational());
            } else {
                return l;
            }
        }
    }

    private Expr parseRelational() {
        Expr l = parseAdditive();
        while (true) {
            skipBlanks();
            int op;
            if (cur() == '<' && at(p + 1) == '=') {
                op = XPathAst.OP_LE;
                p += 2;
            } else if (cur() == '>' && at(p + 1) == '=') {
                op = XPathAst.OP_GE;
                p += 2;
            } else if (cur() == '<') {
                op = XPathAst.OP_LT;
                p++;
            } else if (cur() == '>') {
                op = XPathAst.OP_GT;
                p++;
            } else {
                return l;
            }
            l = new Binary(op, l, parseAdditive());
        }
    }

    private Expr parseAdditive() {
        Expr l = parseMultiplicative();
        while (true) {
            skipBlanks();
            if (cur() == '+') {
                p++;
                l = new Binary(XPathAst.OP_ADD, l, parseMultiplicative());
            } else if (cur() == '-') {
                p++;
                l = new Binary(XPathAst.OP_SUB, l, parseMultiplicative());
            } else {
                return l;
            }
        }
    }

    private Expr parseMultiplicative() {
        Expr l = parseUnary();
        while (true) {
            skipBlanks();
            if (cur() == '*') {
                p++;
                l = new Binary(XPathAst.OP_MUL, l, parseUnary());
            } else if (s.startsWith("div", p)) {
                p += 3;
                l = new Binary(XPathAst.OP_DIV, l, parseUnary());
            } else if (s.startsWith("mod", p)) {
                p += 3;
                l = new Binary(XPathAst.OP_MOD, l, parseUnary());
            } else {
                return l;
            }
        }
    }

    private Expr parseUnary() {
        skipBlanks();
        if (cur() == '-') {
            p++;
            return new Neg(parseUnary());
        }
        return parseUnion();
    }

    private Expr parseUnion() {
        Expr l = parsePathExpr();
        while (true) {
            skipBlanks();
            if (cur() == '|') {
                p++;
                l = new Binary(XPathAst.OP_UNION, l, parsePathExpr());
            } else {
                return l;
            }
        }
    }

    // ---------------------------------------------------------------- paths

    private Expr parsePathExpr() {
        skipBlanks();
        if (atEnd()) {
            throw new XPathError(XPathError.EXPR_ERROR);
        }
        char c = cur();
        if (c == '/') {
            return parseAbsolutePath();
        }
        if (startsPrimary(c)) {
            Expr primary = parsePrimary();
            List<Expr> preds = parsePredicates();
            Expr base = preds.isEmpty() ? primary : new Filter(primary, preds);
            skipBlanks();
            if (cur() == '/') {
                List<Step> steps = new ArrayList<>();
                p++;
                if (cur() == '/') {
                    p++;
                    steps.add(descendantOrSelf());
                }
                parseSteps(steps);
                return new PathExpr(base, false, steps);
            }
            return base;
        }
        List<Step> steps = new ArrayList<>();
        parseSteps(steps);
        return new PathExpr(null, false, steps);
    }

    private Expr parseAbsolutePath() {
        List<Step> steps = new ArrayList<>();
        p++;
        if (cur() == '/') {
            p++;
            steps.add(descendantOrSelf());
            parseSteps(steps);
        } else {
            skipBlanks();
            if (stepStartAhead()) {
                parseSteps(steps);
            }
        }
        return new PathExpr(null, true, steps);
    }

    private static Step descendantOrSelf() {
        return new Step(XPathAst.DESCENDANT_OR_SELF, XPathAst.TEST_NODE, null, null, List.of());
    }

    private boolean stepStartAhead() {
        char c = cur();
        return c == '*' || c == '@' || c == '.' || ncStart(c);
    }

    private void parseSteps(List<Step> steps) {
        while (true) {
            steps.add(parseStep());
            skipBlanks();
            if (cur() != '/') {
                return;
            }
            p++;
            if (cur() == '/') {
                p++;
                steps.add(descendantOrSelf());
            }
        }
    }

    private Step parseStep() {
        skipBlanks();
        if (cur() == '.' && at(p + 1) == '.') {
            p += 2;
            return new Step(XPathAst.PARENT, XPathAst.TEST_NODE, null, null, List.of());
        }
        if (cur() == '.') {
            p++;
            return new Step(XPathAst.SELF, XPathAst.TEST_NODE, null, null, List.of());
        }
        int axis = XPathAst.CHILD;
        if (cur() == '@') {
            axis = XPathAst.ATTRIBUTE;
            p++;
        } else {
            int q = ncEnd(p);
            if (q > 0) {
                int r = skipBlanksFrom(q);
                if (at(r) == ':' && at(r + 1) == ':') {
                    axis = axisOf(s.substring(p, q));
                    p = r + 2;
                }
            }
        }
        skipBlanks();
        Step node = parseNodeTest(axis);
        List<Expr> preds = parsePredicates();
        return new Step(node.axis(), node.test(), node.prefix(), node.local(), preds);
    }

    private static int axisOf(String name) {
        switch (name) {
            case "ancestor":
                return XPathAst.ANCESTOR;
            case "ancestor-or-self":
                return XPathAst.ANCESTOR_OR_SELF;
            case "attribute":
                return XPathAst.ATTRIBUTE;
            case "child":
                return XPathAst.CHILD;
            case "descendant":
                return XPathAst.DESCENDANT;
            case "descendant-or-self":
                return XPathAst.DESCENDANT_OR_SELF;
            case "following":
                return XPathAst.FOLLOWING;
            case "following-sibling":
                return XPathAst.FOLLOWING_SIBLING;
            case "namespace":
                return XPathAst.NAMESPACE;
            case "parent":
                return XPathAst.PARENT;
            case "preceding":
                return XPathAst.PRECEDING;
            case "preceding-sibling":
                return XPathAst.PRECEDING_SIBLING;
            case "self":
                return XPathAst.SELF;
            default:
                throw new XPathError(XPathError.EXPR_ERROR);
        }
    }

    private Step parseNodeTest(int axis) {
        if (cur() == '*') {
            p++;
            return new Step(axis, XPathAst.TEST_STAR, null, null, List.of());
        }
        int q = ncEnd(p);
        if (q < 0) {
            throw new XPathError(XPathError.EXPR_ERROR);
        }
        String first = s.substring(p, q);
        if (at(q) == ':' && at(q + 1) != ':') {
            if (at(q + 1) == '*') {
                p = q + 2;
                return new Step(axis, XPathAst.TEST_PREFIX_STAR, first, null, List.of());
            }
            int r = ncEnd(q + 1);
            if (r < 0) {
                throw new XPathError(XPathError.EXPR_ERROR);
            }
            p = r;
            rejectCallSyntax();
            return new Step(axis, XPathAst.TEST_NAME, first, s.substring(q + 1, r), List.of());
        }
        p = q;
        int open = skipBlanksFrom(q);
        if (at(open) == '(') {
            if (!isNodeType(first)) {
                throw new XPathError(XPathError.EXPR_ERROR);
            }
            p = open + 1;
            return parseNodeType(axis, first);
        }
        return new Step(axis, XPathAst.TEST_NAME, null, first, List.of());
    }

    private void rejectCallSyntax() {
        if (at(skipBlanksFrom(p)) == '(') {
            throw new XPathError(XPathError.EXPR_ERROR);
        }
    }

    private Step parseNodeType(int axis, String type) {
        skipBlanks();
        String target = null;
        if (type.equals("processing-instruction") && (cur() == '"' || cur() == '\'')) {
            target = parseLiteral();
            skipBlanks();
        }
        if (cur() != ')') {
            throw new XPathError(XPathError.UNCLOSED);
        }
        p++;
        int test;
        switch (type) {
            case "node":
                test = XPathAst.TEST_NODE;
                break;
            case "text":
                test = XPathAst.TEST_TEXT;
                break;
            case "comment":
                test = XPathAst.TEST_COMMENT;
                break;
            default:
                test = XPathAst.TEST_PI;
                break;
        }
        return new Step(axis, test, null, target, List.of());
    }

    private List<Expr> parsePredicates() {
        List<Expr> preds = new ArrayList<>();
        while (true) {
            skipBlanks();
            if (cur() != '[') {
                return preds;
            }
            p++;
            Expr e = parseOr();
            skipBlanks();
            if (cur() != ']') {
                throw new XPathError(XPathError.INVALID_PREDICATE);
            }
            p++;
            preds.add(e);
        }
    }

    // ---------------------------------------------------------------- primaries

    private boolean startsPrimary(char c) {
        if (c == '$' || c == '(' || c == '"' || c == '\'' || isDigit(c)) {
            return true;
        }
        if (c == '.') {
            return isDigit(at(p + 1));
        }
        if (!ncStart(c)) {
            return false;
        }
        int q = qnameEnd(p);
        int open = skipBlanksFrom(q);
        if (at(open) != '(') {
            return false;
        }
        String name = s.substring(p, q);
        return name.indexOf(':') >= 0 || !isNodeType(name);
    }

    private Expr parsePrimary() {
        char c = cur();
        if (c == '$') {
            p++;
            int q = qnameEnd(p);
            if (q < 0) {
                throw new XPathError(XPathError.EXPR_ERROR);
            }
            String name = s.substring(p, q);
            p = q;
            return new VarRef(name);
        }
        if (c == '(') {
            p++;
            Expr e = parseOr();
            skipBlanks();
            if (cur() != ')') {
                throw new XPathError(XPathError.EXPR_ERROR);
            }
            p++;
            return e;
        }
        if (c == '"' || c == '\'') {
            return new StrLit(parseLiteral());
        }
        if (isDigit(c) || c == '.') {
            return parseNumber();
        }
        return parseCall();
    }

    private String parseLiteral() {
        char quote = cur();
        int end = s.indexOf(quote, p + 1);
        if (end < 0) {
            throw new XPathError(XPathError.UNFINISHED_LITERAL);
        }
        String text = s.substring(p + 1, end);
        p = end + 1;
        return text;
    }

    private Expr parseNumber() {
        int start = p;
        while (isDigit(cur())) {
            p++;
        }
        if (cur() == '.') {
            p++;
            while (isDigit(cur())) {
                p++;
            }
        }
        if (cur() == 'e' || cur() == 'E') {
            p++;
            if (cur() == '+' || cur() == '-') {
                p++;
            }
            while (isDigit(cur())) {
                p++;
            }
        }
        return new NumLit(XmlXPath.stringToNumber(s.substring(start, p)));
    }

    private Expr parseCall() {
        int q = qnameEnd(p);
        String qname = s.substring(p, q);
        p = skipBlanksFrom(q) + 1;
        String prefix = null;
        String local = qname;
        int colon = qname.indexOf(':');
        if (colon >= 0) {
            prefix = qname.substring(0, colon);
            local = qname.substring(colon + 1);
        }
        List<Expr> args = new ArrayList<>();
        skipBlanks();
        if (cur() == ')') {
            p++;
            return new Call(prefix, local, args);
        }
        while (true) {
            args.add(parseOr());
            skipBlanks();
            if (cur() == ',') {
                p++;
            } else if (cur() == ')') {
                p++;
                return new Call(prefix, local, args);
            } else {
                throw new XPathError(XPathError.EXPR_ERROR);
            }
        }
    }
}
