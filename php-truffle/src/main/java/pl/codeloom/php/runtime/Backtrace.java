package pl.codeloom.php.runtime;

import pl.codeloom.php.core.PhpResource;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.RootCallTarget;
import com.oracle.truffle.api.Truffle;
import com.oracle.truffle.api.bytecode.BytecodeLocation;
import com.oracle.truffle.api.bytecode.Instruction;
import com.oracle.truffle.api.frame.Frame;
import com.oracle.truffle.api.frame.FrameInstance;
import com.oracle.truffle.api.nodes.EncapsulatingNodeReference;
import com.oracle.truffle.api.nodes.Node;
import com.oracle.truffle.api.nodes.RootNode;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;

/**
 * Stack traces as php-src's zend_fetch_debug_backtrace builds them: an entry per call, the innermost first, with
 * the file and line the call was made from (none when internal code made it: "[internal function]"), the
 * function, its class and call type, and its arguments. A call php-src compiles without a frame (strlen, count,
 * call_user_func...) has no entry, and what it calls seems called from its call site.
 */
public final class Backtrace {
    /** debug_backtrace()'s options. */
    public static final int PROVIDE_OBJECT = 1;
    public static final int IGNORE_ARGS = 2;
    /**
     * Set by the trace's builder for a level when the level inside it was called from user code: php-src's
     * include_filename, the included file an include's entry names as its argument.
     */
    private static final int INCLUDED_FILE_KNOWN = 1 << 30;
    /** ini precision's default, which a float argument is shown with. */
    private static final int PRECISION = 14;

    private static final TruffleString FILE = Str.of("file");
    private static final TruffleString LINE = Str.of("line");
    private static final TruffleString FUNCTION = Str.of("function");
    private static final TruffleString CLASS = Str.of("class");
    private static final TruffleString OBJECT = Str.of("object");
    private static final TruffleString TYPE = Str.of("type");
    private static final TruffleString ARGS = Str.of("args");
    private static final HexFormat HEX = HexFormat.of().withUpperCase();
    private static final TruffleString ARROW = Str.of("->");
    private static final TruffleString DOUBLE_COLON = Str.of("::");

    private Backtrace() {
    }

    /** A root whose calls a trace lists: a function or method, a built-in, a generator's body, an included file. */
    public interface Callee {
        /**
         * Adds the entry's keys after file and line, in php-src's order: function, class, object, type, args (an
         * include's: args, function). frame is the call's frame, site the node that made the call (null if none
         * did). False leaves the call out of the trace.
         */
        boolean describe(Frame frame, PhpArray entry, int options, CallSite site);
    }

    /** A node that may make a call, as traces see it: every expression. */
    public interface CallSite {
        /** php-src compiles the call without a frame: the callee isn't listed, and its calls seem made from here. */
        default boolean isFrameless() {
            return false;
        }

        /** include, require, include_once or require_once for an include; null for other calls. */
        default String includeKind() {
            return null;
        }

        /**
         * A built-in compiled in place that calls back (array_map): its name, for the entry php-src's frame of it
         * makes, when call is one of its calls back; null for other calls. What it calls is called from internal
         * code.
         */
        default String inlineBuiltin(Node call) {
            return null;
        }

        /** The arguments of such a built-in's call, from the frame it runs in. */
        default Object[] inlineArguments(Frame frame) {
            return new Object[0];
        }
    }

    /**
     * A frame: its root, the frame itself, and the node in it that made the call above; on bytecode, also the
     * instruction that made it.
     */
    private record Level(RootNode root, Frame frame, Node call, BytecodeLocation instruction) {
        /** The expression the call belongs to; on bytecode, the constant operand describing the call, if any. */
        CallSite site() {
            if (instruction != null) {
                for (Instruction.Argument argument : instruction.getInstruction().getArguments()) {
                    if (argument.getKind() == Instruction.Argument.Kind.CONSTANT
                            && argument.asConstant() instanceof CallSite site) {
                        return site;
                    }
                }
                return null;
            }
            return callSite(call);
        }
    }

    /** The trace of the code running now, leaving out the innermost skip frames (debug_backtrace's own). */
    @TruffleBoundary
    public static PhpArray here(int options, int limit, int skip) {
        List<Level> levels = new ArrayList<>();
        Truffle.getRuntime().iterateFrames(frame -> {
            RootNode root = ((RootCallTarget) frame.getCallTarget()).getRootNode();
            if (root instanceof PhpGenerator.LinkedFrame) {
                // the generators of a yield from chain, unfolded
                for (Object[] linked : PhpGenerator.linkedLevels(
                        frame.getFrame(FrameInstance.FrameAccess.READ_ONLY).getArguments())) {
                    levels.add(new Level((RootNode) linked[0], (Frame) linked[1], null, (BytecodeLocation) linked[2]));
                }
                return null;
            }
            Frame active = SourceLocation.codeFrame(root, frame.getFrame(FrameInstance.FrameAccess.READ_ONLY));
            RootNode code = SourceLocation.codeRoot(root);
            if (code instanceof pl.codeloom.php.bytecode.PhpBytecodeRootNode php && php.leavingFrame(active)) return null;
            levels.add(new Level(code, active, frame.getCallNode(), SourceLocation.callingInstruction(frame)));
            return null;
        }, skip);
        return build(levels, options, limit);
    }

    /**
     * Where the running function was called from, if user code called it (zend_missing_arg_error's
     * EX(prev_execute_data) with ZEND_USER_CODE); null when a built-in did, also one compiled in place (array_map's
     * callback), or the prelude.
     */
    @TruffleBoundary
    public static SourceLocation userCaller() {
        List<Level> levels = new ArrayList<>();
        Truffle.getRuntime().iterateFrames(frame -> {
            RootNode root = ((RootCallTarget) frame.getCallTarget()).getRootNode();
            Frame active = SourceLocation.codeFrame(root, frame.getFrame(FrameInstance.FrameAccess.READ_ONLY));
            RootNode code = SourceLocation.codeRoot(root);
            if (code instanceof pl.codeloom.php.bytecode.PhpBytecodeRootNode php && php.leavingFrame(active)) return null;
            levels.add(new Level(code, active, frame.getCallNode(), SourceLocation.callingInstruction(frame)));
            return levels.size() < 4 ? null : levels;
        });
        int caller = isFrameless(levels, 1) ? 2 : 1;
        if (caller >= levels.size()) {
            return null;
        }
        Level from = levels.get(caller);
        CallSite site = from.site();
        if ((from.call() == null && from.instruction() == null) || (site != null && site.inlineBuiltin(from.call())
                != null) || !SourceLocation.isUserCode(from.root())) {
            return null;
        }
        return SourceLocation.ofCall(from.root(), from.call(), from.instruction());
    }

    /** The trace a Throwable made now records (zend_default_exception_new's). */
    @TruffleBoundary
    public static PhpArray forThrowable() {
        return here(exceptionOptions(), 0, 0);
    }

    private static PhpArray build(List<Level> levels, int requested, int limit) {
        int options = requested & (PROVIDE_OBJECT | IGNORE_ARGS);
        PhpArray trace = new PhpArray();
        // zend_fetch_debug_backtrace's filename at the previous entry: whether it was called from user code
        boolean calledFromFile = false;
        for (int i = 0; i < levels.size() && (limit <= 0 || trace.size() < limit); i++) {
            if (!(levels.get(i).root() instanceof Callee callee) || isFrameless(levels, i)) {
                continue;
            }
            int caller = i + 1;
            if (isFrameless(levels, caller)) {
                caller++;
            }
            Level from = caller < levels.size() ? levels.get(caller) : null;
            Node call = from == null ? null : from.call();
            CallSite site = from == null ? null : from.site();
            String inline = site == null ? null : site.inlineBuiltin(call);
            PhpArray entry = new PhpArray();
            boolean fromFile = from != null && (call != null || from.instruction() != null) && inline == null
                    && SourceLocation.isUserCode(from.root());
            if (fromFile) {
                locate(entry, SourceLocation.ofCall(from.root(), call, from.instruction()));
            }
            if (callee.describe(levels.get(i).frame(), entry, calledFromFile ? options | INCLUDED_FILE_KNOWN
                    : options, site)) {
                trace.append(entry);
                calledFromFile = fromFile;
            }
            if (inline != null) {
                Frame frame = levels.get(caller).frame();
                PhpArray builtin = new PhpArray();
                locate(builtin, SourceLocation.of((Node) site));
                describeCall(builtin, inline, null, null, options, arguments(site.inlineArguments(frame)));
                trace.append(builtin);
                calledFromFile = true;
            }
        }
        return trace;
    }

    private static void locate(PhpArray entry, SourceLocation at) {
        if (!SourceLocation.UNKNOWN.equals(at)) {
            entry.put(FILE, Str.of(at.file()));
            entry.put(LINE, (long) at.line());
        }
    }

    private static PhpArray arguments(Object[] values) {
        PhpArray args = new PhpArray();
        for (Object value : values) {
            args.append(PhpRef.deref(value));
        }
        return args;
    }

    /** Whether the frame at index is a call php-src makes without a frame. */
    private static boolean isFrameless(List<Level> levels, int index) {
        if (index + 1 >= levels.size()) {
            return false;
        }
        CallSite site = levels.get(index + 1).site();
        return site != null && site.isFrameless();
    }

    /** The expression a call node belongs to. */
    private static CallSite callSite(Node call) {
        for (Node node = call; node != null; node = node.getParent()) {
            if (node instanceof CallSite site) {
                return site;
            }
        }
        return null;
    }

    /** Adds function, class, object (with PROVIDE_OBJECT), type and args (unless IGNORE_ARGS) to an entry. */
    /** self: the $this (an object or a Closure), or null for a static call. */
    public static void describeCall(PhpArray entry, String function, String className, Object self, int options,
                                    PhpArray args) {
        entry.put(FUNCTION, Str.of(function));
        if (className != null) {
            entry.put(CLASS, Str.of(className));
            if (self != null && (options & PROVIDE_OBJECT) != 0) {
                entry.put(OBJECT, self);
            }
            entry.put(TYPE, self != null ? ARROW : DOUBLE_COLON);
        }
        if ((options & IGNORE_ARGS) == 0) {
            entry.put(ARGS, args);
        }
    }

    /**
     * Runs a call that a node makes through runtime code (an Iterator's method in foreach, a magic method) with the
     * node as the call's location, so traces show its line as php-src shows the opline's.
     */
    @TruffleBoundary
    public static Object callFrom(Node site, Supplier<Object> call) {
        EncapsulatingNodeReference encapsulating = EncapsulatingNodeReference.getCurrent();
        Node previous = encapsulating.set(site);
        try {
            return call.get();
        } finally {
            encapsulating.set(previous);
        }
    }

    /**
     * An include's entry: the included file as its argument, then include, require... As php-src names the file
     * only when it knows it from the entry before (include_filename: a call made in the file comes first), the
     * innermost include, which the code at the file's top level is in, has no argument; IGNORE_ARGS doesn't apply.
     */
    public static void describeInclude(PhpArray entry, String kind, String path, int options) {
        // eval has no argument (zend_fetch_debug_backtrace's build_filename_arg 0)
        if ((options & INCLUDED_FILE_KNOWN) != 0 && !kind.equals("eval")) {
            entry.put(ARGS, PhpArray.list(Str.of(path)));
        }
        entry.put(FUNCTION, Str.of(kind));
    }

    /** The options a Throwable's trace is taken with: its arguments unless zend.exception_ignore_args. */
    public static int exceptionOptions() {
        return PhpContext.get(null).ini().exceptionIgnoreArgs() ? IGNORE_ARGS : 0;
    }

    /** zend_trace_to_string: "#0 file(line): Class->function(args)" per entry, then "#n {main}" if asked. */
    @TruffleBoundary
    public static TruffleString traceToString(PhpArray trace, boolean includeMain) {
        int maxLength = PhpContext.get(null).ini().exceptionStringParamMaxLen();
        ByteBuilder out = new ByteBuilder();
        long number = 0;
        for (int p = trace.firstPosition(); p >= 0; p = trace.nextPosition(p)) {
            if (!(PhpRef.deref(trace.valueAt(p)) instanceof PhpArray entry)) {
                continue;
            }
            out.write('#');
            out.writeLong(number++);
            out.write(' ');
            Object file = entry.get(FILE);
            if (file == null) {
                out.writeAscii("[internal function]: ");
            } else if (!(file instanceof TruffleString name)) {
                out.writeAscii("[unknown file]: ");
            } else {
                out.write(name);
                out.write('(');
                out.writeLong(entry.get(LINE) instanceof Long line ? line : 0);
                out.writeAscii("): ");
            }
            appendKey(out, entry, CLASS);
            appendKey(out, entry, TYPE);
            appendKey(out, entry, FUNCTION);
            out.write('(');
            if (entry.get(ARGS) instanceof PhpArray args && args.size() > 0) {
                for (int a = args.firstPosition(); a >= 0; a = args.nextPosition(a)) {
                    if (args.keyAt(a) instanceof TruffleString name) {
                        out.write(name);
                        out.writeAscii(": ");
                    }
                    appendArgument(out, PhpRef.deref(args.valueAt(a)), maxLength);
                }
                out.truncate(out.size() - 2);
            }
            out.writeAscii(")\n");
        }
        if (includeMain) {
            out.write('#');
            out.writeLong(number);
            out.writeAscii(" {main}");
        }
        return out.toStr();
    }

    private static void appendKey(ByteBuilder out, PhpArray entry, TruffleString key) {
        Object value = entry.get(key);
        if (value instanceof TruffleString text) {
            // TRACE_APPEND_KEY appends a C string: an anonymous class's name ends at its NUL
            String name = Str.java(text);
            int nul = name.indexOf('\0');
            out.write(nul < 0 ? text : Str.of(name.substring(0, nul)));
        } else if (value != null) {
            out.writeAscii("[unknown]");
        }
    }

    /** _build_trace_args: a scalar as smart_str_append_scalar shows it, a string truncated; then ", ". */
    private static void appendArgument(ByteBuilder out, Object value, int maxLength) {
        if (appendZval(out, value, maxLength)) {
            out.writeAscii(", ");
            return;
        }
        if (value instanceof PhpArray) {
            out.writeAscii("Array");
        } else if (value instanceof PhpClosure) {
            out.writeAscii("Object(Closure)");
        } else if (value instanceof PhpObject object) {
            out.writeAscii("Object(");
            out.write(Str.of(object.getPhpClass().getName()));
            out.write(')');
        } else if (value instanceof PhpResource resource) {
            out.writeAscii("Resource id #");
            out.writeLong(resource.getId());
        }
        out.writeAscii(", ");
    }

    /**
     * smart_str_append_zval: a scalar as smart_str_append_scalar shows it (a string quoted, escaped and cut to
     * maxLength bytes), an enum case as Class::Case; false, appending nothing, for an array, other object or resource.
     */
    public static boolean appendZval(ByteBuilder out, Object value, int maxLength) {
        if (value == PhpNull.NULL || value == null) {
            out.writeAscii("NULL");
        } else if (value instanceof Boolean b) {
            out.writeAscii(b ? "true" : "false");
        } else if (value instanceof Long l) {
            out.writeLong(l);
        } else if (value instanceof Double d) {
            String text = Convert.gcvt(d, PRECISION, 'E');
            out.writeAscii(text);
            if (Double.isFinite(d) && text.indexOf('.') < 0) {
                out.writeAscii(".0");
            }
        } else if (value instanceof TruffleString s) {
            byte[] bytes = Str.bytes(s);
            out.write('\'');
            appendEscaped(out, bytes, Math.min(bytes.length, maxLength));
            if (bytes.length > maxLength) {
                out.writeAscii("...");
            }
            out.write('\'');
        } else if (value instanceof PhpObject object && object.getPhpClass().isEnum()) {
            out.write(Str.of(object.getPhpClass().getName()));
            out.writeAscii("::");
            out.write((TruffleString) object.getProperty("name"));
        } else {
            return false;
        }
        return true;
    }

    /** smart_str_append_escaped: control bytes, backslash and bytes above 126 as C escapes. */
    private static void appendEscaped(ByteBuilder out, byte[] bytes, int length) {
        for (int i = 0; i < length; i++) {
            int c = bytes[i] & 0xFF;
            if (c >= 32 && c != '\\' && c <= 126) {
                out.write(c);
                continue;
            }
            out.write('\\');
            switch (c) {
                case '\n' -> out.write('n');
                case '\r' -> out.write('r');
                case '\t' -> out.write('t');
                case '\f' -> out.write('f');
                case 0x0B -> out.write('v');
                case '\\' -> out.write('\\');
                case 0x1B -> out.write('e');
                default -> {
                    out.write('x');
                    out.writeAscii(HEX.toHexDigits((byte) c));
                }
            }
        }
    }
}
