package pl.codeloom.php.parser;

import pl.codeloom.php.runtime.Phases;

import java.util.List;
import java.util.Map;

/**
 * A zend_ast node as php-ast exports it (see tools/ast-export.php). Children are positional for list kinds and
 * named otherwise. Leaf values are String (UTF-8 text), byte[] (non-UTF-8 bytes), Long, Double or null.
 */
public final class Ast {
    public final String kind;
    public final int flags;
    public final int line;
    public final int endLine;
    /** True when this AST_BINARY_OP(|>) has an unparenthesized arrow function on the right (zend_compile_pipe error). */
    public final boolean barePipeArrow;
    private final List<Object> list;
    private final Map<String, Object> named;

    /** list: the positional children of a list kind, else null; named: the named children, else null. */
    public Ast(String kind, int flags, int line, int endLine, List<Object> list, Map<String, Object> named) {
        this(kind, flags, line, endLine, list, named, false);
    }

    /** Same as {@link #Ast(String, int, int, int, List, Map)} with parser-only pipe metadata. */
    public Ast(String kind, int flags, int line, int endLine, List<Object> list, Map<String, Object> named,
            boolean barePipeArrow) {
        this.kind = kind;
        this.flags = flags;
        this.line = line;
        this.endLine = endLine;
        this.barePipeArrow = barePipeArrow;
        this.list = list;
        this.named = named;
    }

    /** Positional children of a list kind (empty for kinds without children). */
    public List<Object> children() {
        return list != null ? list : List.of();
    }

    public int size() {
        return list != null ? list.size() : 0;
    }

    public Object child(int index) {
        return list.get(index);
    }

    /** The named children's values (expr, stmts, ...), in no particular order. */
    public java.util.Collection<Object> namedValues() {
        return named != null ? named.values() : List.of();
    }

    /** The positional children as read, or null for a node with named children (for comparing trees). */
    List<Object> listOrNull() {
        return list;
    }

    /** The named children as read, in the export's order, or null for a list node. */
    Map<String, Object> namedOrNull() {
        return named;
    }

    public Object get(String name) {
        return named != null ? named.get(name) : null;
    }

    /**
     * The "stmts" child as a tree: a function's, method's or closure's body, read from the export each time it is
     * asked for ({@link AstBody}), so a caller reads it once and lets it go; any other node's statements as they are.
     */
    public Ast body() {
        Object stmts = get("stmts");
        if (stmts instanceof AstBody unread) {
            int outer = Phases.enter(Phases.BODY);
            try {
                Phases.bodyRead(unread.size());
                return unread.read();
            } finally {
                Phases.exit(outer);
            }
        }
        return stmts instanceof Ast ast ? ast : null;
    }

    /** Whether the code yields: a yield in it, not in a function, closure or class nested in it. */
    public static boolean containsYield(Object value) {
        if (!(value instanceof Ast node)) {
            return false;
        }
        switch (node.kind) {
            case "AST_YIELD":
            case "AST_YIELD_FROM":
                return true;
            case "AST_CLOSURE":
            case "AST_ARROW_FUNC":
            case "AST_FUNC_DECL":
            case "AST_CLASS":
            case "AST_METHOD":
                return false;
            default:
                break;
        }
        for (Object child : node.children()) {
            if (containsYield(child)) {
                return true;
            }
        }
        for (Object child : node.namedValues()) {
            if (containsYield(child)) {
                return true;
            }
        }
        return false;
    }

    public Ast node(String name) {
        Object child = get(name);
        return child instanceof Ast ast ? ast : null;
    }

    /** A named child that holds a name or identifier (an AST_NAME node's text, or a plain string). */
    public String text(String name) {
        Object child = get(name);
        if (child instanceof String s) {
            return s;
        }
        if (child instanceof Ast ast && ast.get("name") instanceof String s) {
            return s;
        }
        return null;
    }

    public boolean is(String expectedKind) {
        return kind.equals(expectedKind);
    }

    @Override
    public String toString() {
        return kind + "@" + line;
    }
}
