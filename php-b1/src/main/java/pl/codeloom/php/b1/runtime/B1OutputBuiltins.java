package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.SprintfCore;

import pl.codeloom.php.ir.PhpFloatFormat;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/**
 * main/output.c's output control on B1 (ob_* over the request's stack of {@link B1BuiltinState.OutputBuffer}s,
 * flushed to the SAPI when the request ends), printf and vprintf, print_r and var_export of scalars and arrays.
 */
final class B1OutputBuiltins extends B1Module {
    private static final int OB_START = 0, OB_GET_CONTENTS = 1, OB_GET_CLEAN = 2, OB_END_CLEAN = 3, OB_END_FLUSH = 4,
            OB_FLUSH = 5, OB_CLEAN = 6, OB_GET_LENGTH = 7, OB_GET_LEVEL = 8, OB_LIST_HANDLERS = 9, OB_GET_FLUSH = 10,
            FLUSH = 11, PRINTF = 12, VPRINTF = 13, PRINT_R = 14, VAR_EXPORT = 15, OB_IMPLICIT_FLUSH = 16,
            OB_GET_STATUS = 17;

    // php_output_handler_status flags (main/php_output.h)
    private static final int START = 1, CLEAN = 2, FLUSHED = 4, FINAL = 8;
    private static final int CLEANABLE = 0x10, FLUSHABLE = 0x20, REMOVABLE = 0x40;
    // a handler's own flags in ob_get_status(): PHP_OUTPUT_HANDLER_USER, _STARTED, _DISABLED, _PROCESSED
    private static final int USER = 0x1, STARTED = 0x1000, DISABLED = 0x2000, PROCESSED = 0x4000;

    static void register(B1BuiltinRegistry.Builder b) {
        B1OutputBuiltins m = new B1OutputBuiltins();
        b.add("ob_start", m, OB_START);
        b.add("ob_get_contents", m, OB_GET_CONTENTS);
        b.add("ob_get_clean", m, OB_GET_CLEAN);
        b.add("ob_end_clean", m, OB_END_CLEAN);
        b.add("ob_end_flush", m, OB_END_FLUSH);
        b.add("ob_flush", m, OB_FLUSH);
        b.add("ob_clean", m, OB_CLEAN);
        b.add("ob_get_length", m, OB_GET_LENGTH);
        b.add("ob_get_level", m, OB_GET_LEVEL);
        b.add("ob_list_handlers", m, OB_LIST_HANDLERS);
        b.add("ob_get_flush", m, OB_GET_FLUSH);
        b.add("ob_implicit_flush", m, OB_IMPLICIT_FLUSH);
        b.add("ob_get_status", m, OB_GET_STATUS);
        b.add("flush", m, FLUSH);
        b.add("printf", m, PRINTF);
        b.add("vprintf", m, VPRINTF);
        b.add("print_r", m, PRINT_R);
        b.add("var_export", m, VAR_EXPORT);
    }

    // ------------------------------------------------------------------ the buffer stack

    /**
     * Output while buffers are active goes to the innermost whose handler isn't disabled (past them all, to the
     * SAPI); a chunk size flushes that buffer when reached. Output from a running handler stops B1 (php-src keeps it
     * in the handler's buffer, which the handler's result replaces, and deprecates it).
     */
    static void buffer(B1RequestContext ctx, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        buffer(ctx, bytes, 0, bytes.length);
    }

    static void buffer(B1RequestContext ctx, byte[] bytes, int off, int len) {
        B1BuiltinState state = state(ctx);
        if (state.running != null) throw ctx.unsupported("output from an output buffer's handler");
        below(ctx, state.buffers.size(), bytes, off, len);
    }

    /**
     * Writes bytes to the level below the buffer at index (php_output_write once the buffer is out of the way):
     * the first buffer under it whose handler isn't disabled, or the SAPI.
     */
    private static void below(B1RequestContext ctx, int index, byte[] bytes) {
        if (bytes == null || bytes.length == 0) return;
        below(ctx, index, bytes, 0, bytes.length);
    }

    private static void below(B1RequestContext ctx, int index, byte[] bytes, int off, int len) {
        if (bytes == null || len <= 0) return;
        java.util.ArrayList<B1BuiltinState.OutputBuffer> buffers = state(ctx).buffers;
        int target = Math.min(index, buffers.size()) - 1;
        while (target >= 0 && buffers.get(target).disabled) target--;
        if (target < 0) { ctx.write(bytes, off, len); return; }
        B1BuiltinState.OutputBuffer lower = buffers.get(target);
        lower.grow(len);
        lower.data.write(bytes, off, len);
        if (lower.chunkSize > 0 && lower.data.size() >= lower.chunkSize) pass(ctx, target, 0);
    }

    /**
     * What a handler's run passes on (null: nothing) and what it threw, which the operation raises once it has
     * finished (the buffer popped, the output written below), as php-src leaves the exception pending.
     */
    private record Processed(byte[] output, Throwable thrown) {
        static final Processed NONE = new Processed(null, null);
    }

    /**
     * php_output_handler_op: the buffer's bytes through its handler with the mode's flags (START the first time),
     * the buffer then empty. A disabled handler isn't called and passes nothing; while a builtin holds a pending
     * throw (PhpHost#exceptionPending) the call fails without running, as a false does. False or a throw (B1 declining
     * something included) disables the handler and passes the bytes on as they are; true passes nothing; anything
     * else is converted to a string while the handler still counts as running (an object that can't be converted
     * throws, passing nothing). The result is released then: its destructor's throw is chained onto the
     * conversion's, and the converted bytes still pass on.
     */
    private static Processed handle(B1RequestContext ctx, B1BuiltinState.OutputBuffer buffer, int mode, boolean shutdown) {
        B1BuiltinState state = state(ctx);
        if (buffer.disabled) return Processed.NONE;
        byte[] input = buffer.data.toByteArray();
        buffer.data.reset();
        if (buffer.callback == null) {
            // php_output_handler_default_func passes the buffer on
            buffer.started = buffer.processed = true;
            return new Processed(input, null);
        }
        int flags = mode | (buffer.started ? 0 : START);
        buffer.started = true;
        if (host(ctx).exceptionPending()) {
            // zend_call_function calls nothing while an exception is pending (an argument's destructor or a builtin's
            // held throw): the call failed
            failed(buffer);
            return new Processed(input, null);
        }
        state.running = buffer;
        try {
            Object result;
            try {
                result = ctx.callChecked(buffer.target, buffer.self, buffer.callback,
                        new Object[] {B1Bytes.wrap(input), (long) flags});
            } catch (B1Exit exit) {
                failed(buffer);
                return new Processed(shutdown ? null : input, exit);
            } catch (Throwable thrown) {
                failed(buffer);
                // at the request's end no PHP frame runs: the throw is zend_exception_error's at once and bails out
                // of php_output_end_all before the bytes pass on (as unwind_exit does)
                return new Processed(shutdown ? null : input, thrown);
            }
            byte[] out = null;
            Throwable pending = null;
            try {
                if (Boolean.FALSE.equals(result)) {
                    failed(buffer);
                    out = input;
                } else {
                    buffer.processed = true;
                    if (!Boolean.TRUE.equals(result)) out = ctx.stringBytes(result);
                }
            } catch (Throwable thrown) { pending = thrown; }
            return new Processed(out, B1Thrown.released(ctx, result, pending));
        } finally { state.running = null; }
    }

    /** PHP_OUTPUT_HANDLER_FAILURE: the handler is disabled and its buffer goes with the output (size 0). */
    private static void failed(B1BuiltinState.OutputBuffer buffer) {
        buffer.disabled = true;
        buffer.size = 0;
    }

    /** php_output_handler_status: one level's entry in ob_get_status(). */
    private static B1Array status(B1RequestContext ctx, B1BuiltinState.OutputBuffer buffer, int level) {
        long flags = buffer.flags & 0xf0 | (buffer.callback == null ? 0 : USER) | (buffer.started ? STARTED : 0)
                | (buffer.disabled ? DISABLED : 0) | (buffer.processed ? PROCESSED : 0);
        B1Array status = new B1Array(7);
        status.put(ctx, "name", B1Bytes.ofUtf8(buffer.name));
        status.put(ctx, "type", buffer.callback == null ? 0L : (long) USER);
        status.put(ctx, "flags", flags);
        status.put(ctx, "level", (long) level);
        status.put(ctx, "chunk_size", buffer.chunkSize);
        status.put(ctx, "buffer_size", buffer.size);
        status.put(ctx, "buffer_used", (long) buffer.data.size());
        return status;
    }

    /** Passes the buffer at index through its handler down one level (ob_flush, a full chunk), then raises its throw. */
    private static void pass(B1RequestContext ctx, int index, int mode) {
        B1BuiltinState.OutputBuffer buffer = state(ctx).buffers.get(index);
        Processed processed = handle(ctx, buffer, mode, false);
        Throwable pending = processed.thrown();
        try { below(ctx, index, processed.output()); }
        catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        B1Thrown.propagate(pending);
    }

    /**
     * php_output_stack_pop: the innermost buffer's bytes through its handler (FINAL), the buffer popped, what the
     * handler passed on written below unless discarded, then the handler freed; whatever the handler did, the level
     * goes and its callback is released before the handler's throw is raised.
     */
    private static void end(B1RequestContext ctx, boolean flush) { end(ctx, flush, false); }
    private static void end(B1RequestContext ctx, boolean flush, boolean shutdown) {
        java.util.ArrayList<B1BuiltinState.OutputBuffer> buffers = state(ctx).buffers;
        int index = buffers.size() - 1;
        B1BuiltinState.OutputBuffer buffer = buffers.get(index);
        Throwable pending = null;
        byte[] out = null;
        try {
            Processed processed = handle(ctx, buffer, flush ? FINAL : CLEAN | FINAL, shutdown);
            out = processed.output();
            pending = processed.thrown();
        } catch (Throwable ex) { pending = ex; }
        buffers.remove(index);
        ctx.updateDiagnosticsRunCode();
        if (flush) {
            try { below(ctx, index, out); }
            catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        pending = B1Thrown.released(ctx, buffer.callback, pending);
        B1Thrown.propagate(B1Object.unpinned(ctx, buffer.self, pending));
    }

    /** php_output_end_all at the request's end: every buffer flushed, innermost first. */
    static void endAll(B1RequestContext ctx) {
        Throwable pending = null;
        while (!state(ctx).buffers.isEmpty()) {
            try { end(ctx, true, true); }
            catch (B1Exit | B1Thrown bail) {
                pending = bail instanceof B1Exit ? ctx.shutdownFailure(bail, pending) : B1Thrown.chain(ctx, bail, pending);
                // unwind_exit, or a handler's throw (reported at once with no frame running, then zend_bailout),
                // aborts php_output_end_all: remaining handlers are freed without being called.
                while (!state(ctx).buffers.isEmpty()) {
                    state(ctx).buffers.getLast().disabled = true;
                    try { end(ctx, false, true); }
                    catch (Throwable failure) { pending = ctx.shutdownFailure(failure, pending); }
                }
            } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        }
        B1Thrown.propagate(pending);
    }

    private static boolean none(B1RequestContext ctx, String message) {
        if (!state(ctx).buffers.isEmpty()) return false;
        ctx.diagnostic("Notice", message);
        return true;
    }

    /**
     * The innermost level's flags lack the ability (PHP_OUTPUT_HANDLER_CLEANABLE, _FLUSHABLE, _REMOVABLE; 0: none
     * asked): php-src's notice "Failed to VERB buffer of NAME (LEVEL)", nothing done; false when it has it.
     */
    private static boolean refused(B1RequestContext ctx, B1Builtin fn, int ability, String verb) {
        java.util.ArrayList<B1BuiltinState.OutputBuffer> buffers = state(ctx).buffers;
        B1BuiltinState.OutputBuffer buffer = buffers.getLast();
        if (ability != 0 && (buffer.flags & ability) != 0) return false;
        ctx.diagnostic("Notice", fn.name + "(): Failed to " + verb + " buffer of " + buffer.name + " (" + (buffers.size() - 1) + ")");
        return true;
    }

    /**
     * php_output_lock_error: starting, flushing, cleaning or ending a buffer while a handler runs is a fatal error
     * in php-src ("Cannot use output buffering in output buffering display handlers", every buffer discarded). B1
     * has no fatal errors: it stops.
     */
    private static void unlocked(B1RequestContext ctx, B1Builtin fn) {
        if (state(ctx).running != null) throw ctx.unsupported(fn.name + "() while an output handler runs (php-src's "
                + "fatal \"Cannot use output buffering in output buffering display handlers\")");
    }

    /** The handler's name in ob_list_handlers(): "default output handler", a function's name, Class::method. */
    private static String handlerName(B1RequestContext ctx, Object callback) {
        if (callback == null) return "default output handler";
        if (callback instanceof B1Closure closure) {
            // zend_get_callable_name: a closure's function name ({closure:file:line}), a fake closure's as created
            String display = closure.body.display == null ? "" : closure.body.display;
            int at = display.indexOf("{closure:");
            return closure.fake || at < 0 ? display : display.substring(at);
        }
        if (callback instanceof B1Bytes || callback instanceof String) return callback.toString();
        if (callback instanceof B1Array pair && pair.size() == 2) {
            Object target = pair.get(0L), method = pair.get(1L);
            String owner = target instanceof B1Object obj ? ctx.typeName(obj) : String.valueOf(target);
            return owner + "::" + method;
        }
        if (callback instanceof B1Object obj) return ctx.typeName(obj) + "::__invoke";
        return "???";
    }

    // ------------------------------------------------------------------ the functions

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        java.util.ArrayList<B1BuiltinState.OutputBuffer> buffers = state(ctx).buffers;
        switch (fn.id) {
            case OB_START: {
                // the handler is held from the start, as php-src's frame holds it: chunk_size's or flags'
                // deprecation can run a chunked buffer's handler, which may clear the variable (or
                // call_user_func_array()'s array) it came from
                Object callback = has(args, 0) ? args[0] : null;
                Object[] held = hold(callback);
                Object started = null;
                Throwable pending = null;
                try { started = start(ctx, fn, args, callback, buffers); }
                catch (Throwable ex) { pending = ex; }
                B1Thrown.propagate(release(ctx, held, pending));
                return started;
            }
            case OB_GET_CONTENTS:
                return buffers.isEmpty() ? Boolean.FALSE : B1Bytes.wrap(buffers.getLast().data.toByteArray());
            case OB_GET_LENGTH:
                return buffers.isEmpty() ? Boolean.FALSE : (Object) (long) buffers.getLast().data.size();
            case OB_GET_LEVEL: return (long) buffers.size();
            case OB_GET_CLEAN: {
                if (buffers.isEmpty()) return Boolean.FALSE;
                byte[] contents = buffers.getLast().data.toByteArray();
                // php_output_discard of a level ob_start() made unremovable: the contents, the level stays
                if (refused(ctx, fn, REMOVABLE, "discard")) refused(ctx, fn, 0, "delete");
                else { unlocked(ctx, fn); end(ctx, false); }
                return B1Bytes.wrap(contents);
            }
            case OB_GET_FLUSH: {
                if (none(ctx, "ob_get_flush(): Failed to delete and flush buffer. No buffer to delete or flush")) return Boolean.FALSE;
                byte[] contents = buffers.getLast().data.toByteArray();
                if (refused(ctx, fn, REMOVABLE, "send")) refused(ctx, fn, 0, "delete");
                else { unlocked(ctx, fn); end(ctx, true); }
                return B1Bytes.wrap(contents);
            }
            case OB_END_CLEAN: {
                if (none(ctx, "ob_end_clean(): Failed to delete buffer. No buffer to delete")) return Boolean.FALSE;
                if (refused(ctx, fn, REMOVABLE, "discard")) return Boolean.FALSE;
                unlocked(ctx, fn);
                end(ctx, false);
                return Boolean.TRUE;
            }
            case OB_END_FLUSH: {
                if (none(ctx, "ob_end_flush(): Failed to delete and flush buffer. No buffer to delete or flush")) return Boolean.FALSE;
                if (refused(ctx, fn, REMOVABLE, "send")) return Boolean.FALSE;
                unlocked(ctx, fn);
                end(ctx, true);
                return Boolean.TRUE;
            }
            case OB_FLUSH: {
                if (none(ctx, "ob_flush(): Failed to flush buffer. No buffer to flush")) return Boolean.FALSE;
                if (refused(ctx, fn, FLUSHABLE, "flush")) return Boolean.FALSE;
                unlocked(ctx, fn);
                pass(ctx, buffers.size() - 1, FLUSHED);
                return Boolean.TRUE;
            }
            case OB_CLEAN: {
                if (none(ctx, "ob_clean(): Failed to delete buffer. No buffer to delete")) return Boolean.FALSE;
                if (refused(ctx, fn, CLEANABLE, "delete")) return Boolean.FALSE;
                unlocked(ctx, fn);
                // php_output_clean: the handler is told, what it returns is dropped
                B1Thrown.propagate(handle(ctx, buffers.getLast(), CLEAN, false).thrown());
                return Boolean.TRUE;
            }
            case OB_LIST_HANDLERS: {
                B1Array names = new B1Array(buffers.size());
                for (B1BuiltinState.OutputBuffer buffer : buffers) names.append(ctx, B1Bytes.ofUtf8(buffer.name));
                return names;
            }
            case OB_IMPLICIT_FLUSH: { if (has(args, 0)) bool(ctx, fn, args[0], 0); return null; }
            case OB_GET_STATUS: {
                // the current level's status, or with full_status every level's from the outermost; [] without any
                boolean full = bool(ctx, fn, args, 0, false);
                if (buffers.isEmpty()) return new B1Array(0);
                if (!full) return status(ctx, buffers.getLast(), buffers.size() - 1);
                B1Array levels = new B1Array(buffers.size());
                for (int i = 0; i < buffers.size(); i++) {
                    B1Array level = status(ctx, buffers.get(i), i);
                    levels.append(ctx, level);
                    level.release(ctx);
                }
                return levels;
            }
            case FLUSH: return null;
            case PRINTF: {
                byte[] format = str(ctx, fn, args[0], 0);
                byte[] text = SprintfCore.format(host(ctx), format, java.util.Arrays.copyOfRange(args, 1, args.length), 1);
                ctx.echo(B1Bytes.wrap(text));
                return (long) text.length;
            }
            case VPRINTF: {
                byte[] format = str(ctx, fn, args[0], 0);
                B1Array values = arr(ctx, fn, args[1], 1);
                Object[] list = new Object[values.size()];
                for (int i = 0; i < list.length; i++) list[i] = values.valueAt(i);
                byte[] text = SprintfCore.format(host(ctx), format, list, -1);
                ctx.echo(B1Bytes.wrap(text));
                return (long) text.length;
            }
            case PRINT_R: {
                boolean capture = bool(ctx, fn, args, 1, false);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                printR(ctx, out, args[0], 0, new java.util.IdentityHashMap<>());
                if (capture) return B1Bytes.wrap(out.toByteArray());
                ctx.echo(B1Bytes.wrap(out.toByteArray()));
                return Boolean.TRUE;
            }
            case VAR_EXPORT: {
                boolean capture = bool(ctx, fn, args, 1, false);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                export(ctx, out, args[0], 1, new java.util.IdentityHashMap<>());
                if (capture) return B1Bytes.wrap(out.toByteArray());
                ctx.echo(B1Bytes.wrap(out.toByteArray()));
                return null;
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /**
     * ob_start() with its handler held. "|zll": the handler is a plain value until php_output_handler_create_user
     * checks it, after chunk_size and flags (whose deprecation can run a chunked buffer's handler, which may change
     * what the callable names).
     */
    private static Object start(B1RequestContext ctx, B1Builtin fn, Object[] args, Object callback,
                                java.util.ArrayList<B1BuiltinState.OutputBuffer> buffers) {
        long chunk = lng(ctx, fn, args, 1, 0);
        // the level's abilities (PHP_OUTPUT_HANDLER_ABILITY_FLAGS): ob_clean, ob_flush and ending it check them
        long flags = lng(ctx, fn, args, 2, CLEANABLE | FLUSHABLE | REMOVABLE) & 0xf0;
        unlocked(ctx, fn);
        Checked handler = null;
        if (callback != null) {
            // zend_fcall_info_init: an invalid handler warns with zend_is_callable's reason and no buffer starts;
            // a valid one's object is pinned at once, for as long as the level lasts
            Object checked = B1ArrayBuiltins.check(ctx, callback);
            if (!(checked instanceof B1Callable target)) {
                ctx.diagnostic("Warning", fn.name + "(): " + checked);
                ctx.diagnostic("Notice", fn.name + "(): Failed to create buffer");
                return Boolean.FALSE;
            }
            handler = pinned(ctx, target, callback);
        }
        String name = handlerName(ctx, callback);
        buffers.add(new B1BuiltinState.OutputBuffer(B1Object.retain(callback), handler == null ? null : handler.fn(),
                handler == null ? null : handler.self(), name, chunk < 0 ? 0 : chunk, (int) flags));
        ctx.updateDiagnosticsRunCode();
        return Boolean.TRUE;
    }

    // ------------------------------------------------------------------ print_r, var_export

    private static void spaces(ByteArrayOutputStream out, int n) { for (int i = 0; i < n; i++) out.write(' '); }
    private static void ascii(ByteArrayOutputStream out, String s) { out.writeBytes(s.getBytes(StandardCharsets.UTF_8)); }

    /** zend_print_zval_r_to_buf for scalars and arrays (objects: B1 stops). */
    private static void printR(B1RequestContext ctx, ByteArrayOutputStream out, Object value, int indent,
                               java.util.IdentityHashMap<Object, Boolean> active) {
        if (value instanceof B1Ref ref) value = ref.get();
        if (value instanceof B1Array array) {
            ascii(out, "Array\n");
            if (!array.frozen()) {
                if (active.containsKey(array)) { ascii(out, " *RECURSION*"); return; }
                active.put(array, Boolean.TRUE);
            }
            try {
                spaces(out, indent);
                ascii(out, "(\n");
                for (int i = 0; i < array.size(); i++) {
                    spaces(out, indent + 4);
                    out.write('[');
                    Object key = array.keyAt(i);
                    out.writeBytes(key instanceof Long n ? Long.toString(n).getBytes(StandardCharsets.US_ASCII) : B1Bytes.bytes(key));
                    ascii(out, "] => ");
                    printR(ctx, out, array.rawAt(i), indent + 8, active);
                    out.write('\n');
                }
                spaces(out, indent);
                ascii(out, ")\n");
            } finally { active.remove(array); }
            return;
        }
        if (value instanceof B1Object obj) { printObject(ctx, out, obj, indent, active); return; }
        if (value instanceof B1Closure) throw ctx.unsupported("print_r() of closures");
        out.writeBytes(ctx.stringBytes(value));
    }
    /** zend_print_zval_r_to_buf's objects: the debug properties (__debugInfo's array, else the property table),
     * a mangled name shown as name:protected or name:Class:private. */
    private static void printObject(B1RequestContext ctx, ByteArrayOutputStream out, B1Object obj, int indent,
                                    java.util.IdentityHashMap<Object, Boolean> active) {
        out.writeBytes(ctx.typeName(obj).getBytes(StandardCharsets.UTF_8));
        if (obj.definition().isEnum()) {
            ascii(out, " Enum");
            String backing = obj.definition().backingType();
            if (backing != null) { out.write(':'); ascii(out, backing); }
            out.write('\n');
        } else {
            ascii(out, " Object\n");
        }
        if (active.containsKey(obj)) { ascii(out, " *RECURSION*"); return; }
        B1Callable debug = obj.method(ctx, "__debuginfo");
        Object[] table;
        Object debugResult = null;
        if (debug != null) {
            debugResult = debug.invoke0(ctx, obj);
            if (debugResult != null && !(debugResult instanceof B1Array)) {
                B1Object.release(ctx, debugResult);
                throw ctx.error("Error", "__debuginfo() must return an array");
            }
            B1Array props = debugResult == null ? new B1Array(0) : (B1Array) debugResult;
            table = new Object[props.size() * 2];
            for (int i = 0; i < props.size(); i++) {
                Object key = props.keyAt(i);
                table[2 * i] = key instanceof Long ? key : new String(B1Bytes.bytes(key), StandardCharsets.ISO_8859_1);
                table[2 * i + 1] = props.rawAt(i);
            }
        } else table = obj.propertyTable(ctx);
        active.put(obj, Boolean.TRUE);
        try {
            spaces(out, indent);
            ascii(out, "(\n");
            for (int i = 0; i < table.length; i += 2) {
                spaces(out, indent + 4);
                out.write('[');
                if (table[i] instanceof Long n) ascii(out, Long.toString(n));
                else writePropertyName(out, ((String) table[i]).getBytes(StandardCharsets.ISO_8859_1));
                ascii(out, "] => ");
                printR(ctx, out, table[i + 1], indent + 8, active);
                out.write('\n');
            }
            spaces(out, indent);
            ascii(out, ")\n");
        } finally {
            active.remove(obj);
            B1Object.release(ctx, debugResult);
        }
    }
    /** A property-table key as print_r shows it (zend_unmangle_property_name_ex). */
    private static void writePropertyName(ByteArrayOutputStream out, byte[] key) {
        if (key.length == 0 || key[0] != 0) { out.writeBytes(key); return; }
        int end = 1;
        while (end < key.length && key[end] != 0) end++;
        if (key.length < 3 || key[1] == 0 || end >= key.length - 1) { out.writeBytes(key); return; }
        int nameStart = end + 1;
        int anonymous = nameStart;
        while (anonymous < key.length && key[anonymous] != 0) anonymous++;
        if (anonymous < key.length) nameStart = anonymous + 1;
        out.write(key, nameStart, key.length - nameStart);
        if (key[1] == '*') ascii(out, ":protected");
        else { out.write(':'); out.write(key, 1, end - 1); ascii(out, ":private"); }
    }

    /** php_var_export_ex for scalars, arrays and objects (closures: B1 stops). */
    private static void export(B1RequestContext ctx, ByteArrayOutputStream out, Object value, int level,
                               java.util.IdentityHashMap<Object, Boolean> active) {
        if (value instanceof B1Ref ref) value = ref.get();
        switch (value) {
            case null -> ascii(out, "NULL");
            case Boolean flag -> ascii(out, flag ? "true" : "false");
            case Long n -> ascii(out, n == Long.MIN_VALUE ? "-9223372036854775807-1" : Long.toString(n));
            case Double d -> {
                String repr = PhpFloatFormat.doubleToRepr(d);
                ascii(out, repr);
                if (Double.isFinite(d) && repr.indexOf('.') < 0 && repr.indexOf('e') < 0 && repr.indexOf('E') < 0) ascii(out, ".0");
            }
            case B1Array array -> {
                if (!array.frozen() && active.containsKey(array)) {
                    ctx.diagnostic("Warning", "var_export does not handle circular references");
                    ascii(out, "NULL");
                    return;
                }
                if (!array.frozen()) active.put(array, Boolean.TRUE);
                try {
                    if (level > 1) { out.write('\n'); spaces(out, level - 1); }
                    ascii(out, "array (\n");
                    for (int i = 0; i < array.size(); i++) {
                        Object key = array.keyAt(i);
                        spaces(out, level + 1);
                        if (key instanceof Long n) { ascii(out, Long.toString(n)); ascii(out, " => "); }
                        else { out.write('\''); out.writeBytes(quoted(B1Bytes.bytes(key), false)); ascii(out, "' => "); }
                        export(ctx, out, array.rawAt(i), level + 2, active);
                        ascii(out, ",\n");
                    }
                    if (level > 1) spaces(out, level - 1);
                    out.write(')');
                } finally { active.remove(array); }
            }
            case B1Object obj -> exportObject(ctx, out, obj, level, active);
            case B1Closure closure -> throw ctx.unsupported("var_export() of closures");
            case pl.codeloom.php.core.PhpResource r -> ascii(out, "NULL"); // php_var_export_ex's default
            default -> { out.write('\''); out.writeBytes(quoted(B1Bytes.bytes(value), true)); out.write('\''); }
        }
    }

    /**
     * php_var_export_ex's objects: stdClass as a cast array, any other class through __set_state, every property
     * (protected and private ones too, unmangled) as php_object_element_export writes it.
     */
    private static void exportObject(B1RequestContext ctx, ByteArrayOutputStream out, B1Object obj, int level,
                                     java.util.IdentityHashMap<Object, Boolean> active) {
        if (obj.definition().isEnum()) {
            if (level > 1) { out.write('\n'); spaces(out, level - 1); }
            out.write('\\');
            out.writeBytes(obj.definition().name().getBytes(StandardCharsets.UTF_8));
            ascii(out, "::");
            out.writeBytes(B1Bytes.bytes(obj.read("name")));
            return;
        }
        if (active.containsKey(obj)) {
            ctx.diagnostic("Warning", "var_export does not handle circular references");
            ascii(out, "NULL");
            return;
        }
        active.put(obj, Boolean.TRUE);
        try {
            if (level > 1) { out.write('\n'); spaces(out, level - 1); }
            String name = obj.definition().name();
            boolean standard = name.equalsIgnoreCase("stdClass");
            if (standard) ascii(out, "(object) array(\n");
            else { out.write('\\'); out.writeBytes(name.getBytes(StandardCharsets.UTF_8)); ascii(out, "::__set_state(array(\n"); }
            B1Array splExport = obj instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState spl
                    ? B1SplProps.cast(ctx, spl) : null;
            if (splExport != null) {
                try {
                    for (int i = 0; i < splExport.size(); i++) {
                        Object key = splExport.keyAt(i);
                        spaces(out, level + 2);
                        if (key instanceof Long n) {
                            ascii(out, Long.toString(n.longValue()));
                            ascii(out, " => ");
                        } else {
                            out.write('\'');
                            out.writeBytes(quoted(B1Bytes.bytes(key), false));
                            ascii(out, "' => ");
                        }
                        export(ctx, out, splExport.rawAt(i), level + 2, active);
                        ascii(out, ",\n");
                    }
                } finally {
                    splExport.release(ctx);
                }
            } else {
                Object[] table = obj.propertyTable(ctx);
                for (int i = 0; i < table.length; i += 2) {
                    String key = (String) table[i];
                    // zend_unmangle_property_name: "\0*\0name" and "\0Class\0name" print as name
                    int unmangled = key.startsWith("\0") ? key.indexOf('\0', 1) + 1 : 0;
                    spaces(out, level + 2);
                    out.write('\'');
                    out.writeBytes(quoted(key.substring(unmangled).getBytes(StandardCharsets.ISO_8859_1), false));
                    ascii(out, "' => ");
                    export(ctx, out, table[i + 1], level + 2, active);
                    ascii(out, ",\n");
                }
            }
            if (level > 1) spaces(out, level - 1);
            ascii(out, standard ? ")" : "))");
        } finally { active.remove(obj); }
    }

    /** php_addcslashes(s, "'\\"), then (for values) NUL as ' . "\0" . '. */
    private static byte[] quoted(byte[] s, boolean nul) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(s.length + 8);
        for (byte b : s) {
            if (b == '\'' || b == '\\') { out.write('\\'); out.write(b); }
            else if (b == 0 && nul) out.writeBytes("' . \"\\0\" . '".getBytes(StandardCharsets.US_ASCII));
            else out.write(b);
        }
        return out.toByteArray();
    }
}
