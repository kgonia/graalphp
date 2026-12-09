package pl.codeloom.php.b1.runtime;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** Snapshot the PHP call frames while the allocating instruction is current. */
final class B1Exception {
    private B1Exception() {}

    private static final B1Bytes K_FILE = B1Bytes.ofUtf8("file").sealedKey();
    private static final B1Bytes K_LINE = B1Bytes.ofUtf8("line").sealedKey();
    private static final B1Bytes K_FUNCTION = B1Bytes.ofUtf8("function").sealedKey();
    private static final B1Bytes K_CLASS = B1Bytes.ofUtf8("class").sealedKey();
    private static final B1Bytes K_OBJECT = B1Bytes.ofUtf8("object").sealedKey();
    private static final B1Bytes K_TYPE = B1Bytes.ofUtf8("type").sealedKey();
    private static final B1Bytes K_ARGS = B1Bytes.ofUtf8("args").sealedKey();
    private static final B1Bytes TYPE_STATIC = B1Bytes.ofUtf8("::").sealed();
    private static final B1Bytes TYPE_OBJECT = B1Bytes.ofUtf8("->").sealed();

    static B1Array trace(B1RequestContext ctx,B1Frame frame) {
        return trace(ctx, frame, 0, 0);
    }

    static B1Array trace(B1RequestContext ctx, B1Frame frame, long options, long limit) {
        B1Array trace = (limit > 0 && limit <= 4)
                ? ctx.borrowSmallArray()
                : new B1Array(limit > 0 ? (int) Math.min(limit, 16) : 8);
        boolean provideObject = (options & 1) != 0;
        boolean includeArgs = (options & 2) == 0;
        for (B1Frame f = frame; f != null && !f.isTop() && (limit <= 0 || trace.size() < limit); f = f.caller) {
            boolean hasCaller = f.caller != null;
            B1Callable.TraceMeta meta = f.callee != null ? f.callee.traceMeta() : null;
            boolean hasClass = meta != null && meta.cls() != null;
            boolean hasObj = hasClass && provideObject && f.calledThis != null;
            int cap = (hasCaller ? 2 : 0) + 1 + (hasClass ? 2 : 0) + (hasObj ? 1 : 0) + (includeArgs ? 1 : 0);
            B1Array row = B1Array.unindexed(cap);
            if (hasCaller) {
                B1Bytes file = f.caller.callee != null ? f.caller.callee.traceMeta().file() : null;
                row.appendDistinct(K_FILE, file != null ? file : B1Bytes.EMPTY);
                row.appendDistinct(K_LINE, B1Frame.boxLong(f.caller.line));
            }
            row.appendDistinct(K_FUNCTION, meta != null && meta.func() != null ? meta.func() : B1Bytes.EMPTY);
            if (hasClass) {
                row.appendDistinct(K_CLASS, meta.cls());
                if (hasObj) row.appendDistinct(K_OBJECT, f.calledThis);
                row.appendDistinct(K_TYPE, f.staticCall() ? TYPE_STATIC : TYPE_OBJECT);
            }
            if (includeArgs) {
                B1Array args = f.traceArguments(ctx, true);
                B1Callable sensitive = f.sensitiveCallee();
                if (sensitive != null) args = masked(ctx, sensitive, args);
                row.appendDistinct(K_ARGS, args);
                B1Object.release(ctx, args);
            }
            trace.append(ctx, row);
            B1Object.release(ctx, row);
        }
        return trace;
    }

    /** debug_backtrace_get_args: a #[\SensitiveParameter] parameter's argument (past the declared parameters, the
     * variadic one's) becomes a SensitiveParameterValue holding it. Consumes args. */
    private static B1Array masked(B1RequestContext ctx, B1Callable fn, B1Array args) {
        java.util.BitSet sensitive = fn.sensitiveParams;
        int declared = fn.arity();
        boolean variadic = fn.variadic && declared > 0 && sensitive.get(declared - 1);
        B1Array out = new B1Array(args.size());
        for (int i = 0; i < args.size(); i++) {
            Object key = args.keyAt(i);
            Object value = args.valueAt(i);
            Object next;
            if (i < declared ? sensitive.get(i) : variadic) {
                next = ctx.sensitiveParameterValue(value);
                if (key instanceof B1Bytes) out.putInit(ctx, key, next); else out.append(ctx, next);
                B1Object.release(ctx, next);
            } else {
                if (key instanceof B1Bytes) out.putInit(ctx, key, value); else out.append(ctx, value);
            }
        }
        B1Object.release(ctx, args);
        return out;
    }

    static String traceString(B1RequestContext ctx, B1Array trace) {
        var result = new StringBuilder();
        int n = 0;
        for (int i = 0; i < trace.size(); i++) {
            B1Array row = (B1Array)trace.valueAt(i);
            result.append('#').append(n++).append(' ');
            if (row.contains("file")) result.append(row.get("file")).append('(').append(row.get("line")).append("): ");
            else result.append("[internal function]: ");
            if (row.contains("class")) result.append(row.get("class")).append(row.get("type"));
            result.append(row.get("function")).append('(');
            var args = new StringJoiner(", ");
            B1Array values = (B1Array)row.get("args");
            for (int j = 0; j < values.size(); j++) {
                Object key = values.keyAt(j);
                Object value = values.valueAt(j);
                String formatted = value instanceof String || value instanceof B1Bytes ? quoted(value)
                        : value instanceof B1Object || value instanceof B1Closure ? "Object(" + ctx.typeName(value) + ")"
                        : value instanceof Map || value instanceof B1Array ? "Array" : value == null ? "NULL" : value.toString();
                args.add(key instanceof B1Bytes ? key + ": " + formatted : formatted);
            }
            result.append(args).append(")\n");
        }
        return result.append('#').append(n).append(" {main}").toString();
    }

    static B1Bytes format(B1RequestContext ctx, B1Object exception) {
        var chain = new ArrayList<B1Object>();
        for (Object cur = exception; cur instanceof B1Object obj && B1Thrown.throwable(obj) && !chain.contains(obj); cur = obj.read("previous")) {
            chain.add(obj);
        }
        var out = new java.io.ByteArrayOutputStream();
        for (int i = chain.size() - 1; i >= 0; i--) {
            if (out.size() > 0) out.writeBytes("\n\nNext ".getBytes(StandardCharsets.UTF_8));
            B1Object ex = chain.get(i);
            String cls = ctx.typeName(ex);
            Object rawMsg = ex.read("message");
            byte[] msgBytes = rawMsg == null ? new byte[0] : B1Bytes.bytes(rawMsg instanceof B1Bytes || rawMsg instanceof String ? rawMsg : ctx.string(rawMsg));
            String msgStr = new String(msgBytes, StandardCharsets.ISO_8859_1);
            Object rawFile = ex.read("file");
            byte[] fileBytes = rawFile == null ? new byte[0] : B1Bytes.bytes(rawFile instanceof B1Bytes || rawFile instanceof String ? rawFile : ctx.string(rawFile));
            Object rawLine = ex.read("line");
            long line = rawLine == null ? 0L : (Long) ctx.castLong(rawLine);
            Object rawTrace = ex.read("trace");
            if (!(rawTrace instanceof B1Array traceArr)) {
                throw ctx.error("TypeError", "Trace is not an array");
            }
            out.writeBytes(cls.getBytes(StandardCharsets.UTF_8));
            if (msgBytes.length > 0) {
                out.writeBytes(": ".getBytes(StandardCharsets.UTF_8));
                out.writeBytes(msgBytes);
            }
            boolean andDefined = ("TypeError".equals(cls) || "ArgumentCountError".equals(cls)) && msgStr.contains(", called in ");
            out.writeBytes((andDefined ? " and defined in " : " in ").getBytes(StandardCharsets.UTF_8));
            out.writeBytes(fileBytes);
            out.writeBytes((":" + line + "\nStack trace:\n").getBytes(StandardCharsets.UTF_8));
            out.writeBytes(traceString(ctx, traceArr).getBytes(StandardCharsets.UTF_8));
        }
        return B1Bytes.of(out.toByteArray());
    }

    static String quoted(Object text) {
        byte[] bytes = B1Bytes.bytes(text);
        var result = new StringBuilder("'");
        for (int i = 0; i < Math.min(15, bytes.length); i++) {
            int c = Byte.toUnsignedInt(bytes[i]);
            switch (c) {
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                case '\f' -> result.append("\\f");
                case 11 -> result.append("\\v");
                case 27 -> result.append("\\e");
                case '\\' -> result.append("\\\\");
                default -> {
                    if (c >= 32 && c <= 126) result.append((char)c);
                    else result.append("\\x").append(java.util.HexFormat.of().withUpperCase().toHexDigits(bytes[i]));
                }
            }
        }
        if (bytes.length > 15) result.append("...");
        return result.append("'").toString();
    }
}
