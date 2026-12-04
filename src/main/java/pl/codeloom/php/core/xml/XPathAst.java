package pl.codeloom.php.core.xml;

import java.util.List;

/** The XPath 1.0 abstract syntax tree: what {@link XPathParser} builds and {@link XPathEvaluator} runs. */
final class XPathAst {
    private XPathAst() {
    }

    /** The 13 axes. */
    static final int ANCESTOR = 0;
    static final int ANCESTOR_OR_SELF = 1;
    static final int ATTRIBUTE = 2;
    static final int CHILD = 3;
    static final int DESCENDANT = 4;
    static final int DESCENDANT_OR_SELF = 5;
    static final int FOLLOWING = 6;
    static final int FOLLOWING_SIBLING = 7;
    static final int NAMESPACE = 8;
    static final int PARENT = 9;
    static final int PRECEDING = 10;
    static final int PRECEDING_SIBLING = 11;
    static final int SELF = 12;

    /** Node tests. */
    static final int TEST_NODE = 0;
    static final int TEST_TEXT = 1;
    static final int TEST_COMMENT = 2;
    static final int TEST_PI = 3;
    /** {@code *}. */
    static final int TEST_STAR = 4;
    /** {@code prefix:*}. */
    static final int TEST_PREFIX_STAR = 5;
    /** {@code name} or {@code prefix:name}. */
    static final int TEST_NAME = 6;

    /** Binary operators. */
    static final int OP_OR = 0;
    static final int OP_AND = 1;
    static final int OP_EQ = 2;
    static final int OP_NE = 3;
    static final int OP_LT = 4;
    static final int OP_LE = 5;
    static final int OP_GT = 6;
    static final int OP_GE = 7;
    static final int OP_ADD = 8;
    static final int OP_SUB = 9;
    static final int OP_MUL = 10;
    static final int OP_DIV = 11;
    static final int OP_MOD = 12;
    static final int OP_UNION = 13;

    /** An expression node. */
    sealed interface Expr permits NumLit, StrLit, VarRef, Neg, Binary, Call, Filter, PathExpr {
    }

    record NumLit(double value) implements Expr {
    }

    record StrLit(String value) implements Expr {
    }

    record VarRef(String name) implements Expr {
    }

    record Neg(Expr operand) implements Expr {
    }

    record Binary(int op, Expr left, Expr right) implements Expr {
    }

    record Call(String prefix, String name, List<Expr> args) implements Expr {
    }

    /** {@code primary[pred]...}: predicates over a node-set in document order. */
    record Filter(Expr primary, List<Expr> predicates) implements Expr {
    }

    /**
     * A location path: relative to the context node, absolute ({@code /...}), or continuing a filter / function
     * result ({@code base != null}).
     */
    record PathExpr(Expr base, boolean absolute, List<Step> steps) implements Expr {
    }

    /** One location step. {@code local} is the name (TEST_NAME), the PI target (TEST_PI, may be null). */
    record Step(int axis, int test, String prefix, String local, List<Expr> predicates) {
    }
}
