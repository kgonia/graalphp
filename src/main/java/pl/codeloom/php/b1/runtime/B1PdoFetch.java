package pl.codeloom.php.b1.runtime;

import java.sql.SQLException;
import java.util.Arrays;

import static pl.codeloom.php.b1.runtime.B1PdoClasses.*;

/** Materializes a JDBC row in the requested PHP representation, sharing the cursor with foreach. */
final class B1PdoFetch {
    private B1PdoFetch() {}
    static int base(B1PdoStatement s, int mode) {
        int base = mode & 31;
        if (base == FETCH_DEFAULT) base = s.mode & 31;
        return base;
    }

    static void validate(B1PdoStatement s, int mode, String method, int arg, boolean all) {
        int base = base(s, mode);
        String label = method + "(): Argument #" + arg + (arg == 2 ? " ($fetchMode) " : " ($mode) ");
        if (mode < 0 || mode >= FETCH_SERIALIZE * 2 || base < FETCH_LAZY || base > FETCH_KEY_PAIR)
            throw s.ctx.error("ValueError", label + "must be a bitmask of PDO::FETCH_* constants");
        if ((mode & (FETCH_CLASSTYPE | FETCH_PROPS_LATE | FETCH_SERIALIZE)) != 0 && base != FETCH_CLASS)
            throw s.ctx.error("ValueError", label + "cannot use PDO::FETCH_CLASSTYPE, PDO::FETCH_PROPS_LATE, or PDO::FETCH_SERIALIZE fetch flags with a fetch mode other than PDO::FETCH_CLASS");
        if (!all && base == FETCH_FUNC)
            throw s.ctx.error("ValueError", label + "PDO::FETCH_FUNC can only be used with PDOStatement::fetchAll()");
        if (all && (base == FETCH_LAZY || base == FETCH_INTO))
            throw s.ctx.error("ValueError", label + "PDO::" + (base == FETCH_LAZY ? "FETCH_LAZY" : "FETCH_INTO")
                    + " cannot be used with PDOStatement::fetchAll()");
        if ((mode & FETCH_SERIALIZE) != 0)
            s.ctx.diagnostic("Deprecated", method + "(): The PDO::FETCH_SERIALIZE mode is deprecated");
    }

    static void columnIndex(B1PdoStatement s, String method, Object val, int arg) {
        String label = method + "(): Argument #" + arg;
        if (!(val instanceof Long index)) throw s.ctx.error("TypeError", label + " must be of type int, " + s.ctx.typeName(val) + " given");
        if (index < 0) throw s.ctx.error("ValueError", label + " must be greater than or equal to 0");
    }

    static void checkClass(B1PdoStatement s, Object[] args, String method, int arg) {
        if (args.length == 0) return;
        if (!(args[0] instanceof String || args[0] instanceof B1Bytes))
            throw s.ctx.error("TypeError", method + "(): Argument #" + arg + " must be of type string, " + s.ctx.typeName(args[0]) + " given");
        if (s.ctx.classRuntime.lookup(s.ctx.string(args[0]), true) == null)
            throw s.ctx.error("TypeError", method + "(): Argument #" + arg + " must be a valid class");
        ctorArgs(s, args);
    }

    static Object one(B1PdoStatement s, int mode, Object[] args) throws SQLException {
        int resolved = mode == FETCH_DEFAULT ? s.mode : mode;
        validate(s, mode, "PDOStatement::fetch", 1, false);
        Object[] row = s.next();
        return row == null ? false : render(s, resolved, row, 0, args);
    }

    static Object all(B1PdoStatement s, int mode, Object[] args) throws SQLException {
        int resolved = mode == FETCH_DEFAULT ? s.mode : mode;
        if (mode == FETCH_DEFAULT && args.length == 0) args = s.modeArgs;
        int base = base(s, resolved);
        validate(s, resolved, "PDOStatement::fetchAll", 1, true);
        if (mode != FETCH_DEFAULT) {
            if (base == FETCH_CLASS) checkClass(s, args, "PDOStatement::fetchAll", 2);
            if (base == FETCH_COLUMN && args.length != 0) columnIndex(s, "PDOStatement::fetchAll", args[0], 2);
            int max = base == FETCH_CLASS ? 2 : base == FETCH_COLUMN || base == FETCH_FUNC ? 1 : 0;
            if (args.length > max) throw s.ctx.error("ArgumentCountError", "PDOStatement::fetchAll() expects "
                    + (max == 0 ? "exactly" : "at most") + " " + (max + 1) + " argument for the fetch mode provided, "
                    + (args.length + 1) + " given");
        }
        if (base == FETCH_FUNC) {
            if (args.length != 1) throw s.ctx.error("ArgumentCountError", "PDOStatement::fetchAll() expects exactly 2 argument for PDO::FETCH_FUNC, " + (args.length + 1) + " given");
            if (!s.ctx.isCallable(args[0])) throw s.ctx.error("TypeError", "PDOStatement::fetchAll() requires a callable for PDO::FETCH_FUNC");
        }
        boolean unique = (resolved & FETCH_UNIQUE) != 0;
        boolean grouped = unique || (resolved & FETCH_GROUP) != 0;
        B1Array result = new B1Array(0);
        try {
            Object[] row;
            while ((row = s.next()) != null) {
                if (base == FETCH_KEY_PAIR) {
                    checkPair(row);
                    result.put(s.ctx, pairKey(s, row[0]), row[1]);
                } else if (grouped) {
                    Object key = s.ctx.string(row[0]);
                    Object val;
                    if (base == FETCH_COLUMN) {
                        int col = args.length == 0 ? 1 : (int) s.ctx.coreHost().toLong(args[0]);
                        if (!unique && args.length != 0) { key = s.ctx.string(s.column(row, col)); col = 0; }
                        val = s.column(row, col);
                    } else val = render(s, resolved, row, 1, args);
                    try {
                        if (unique) result.put(s.ctx, key, val);
                        else {
                            Object canonical = s.ctx.arrayKey(key);
                            B1Array group = (B1Array) result.get(canonical);
                            if (group == null) {
                                group = new B1Array(1);
                                s.ctx.coreHost().putOwned(result, canonical, group);
                            }
                            group.append(s.ctx, val);
                        }
                    } finally { B1Object.release(s.ctx, val); }
                } else s.ctx.coreHost().appendOwned(result, render(s, resolved, row, 0, args));
            }
            return result;
        } catch (SQLException | RuntimeException | Error ex) {
            B1Object.release(s.ctx, result);
            throw ex;
        }
    }

    static Object render(B1PdoStatement s, int mode, Object[] row, int start, Object[] args) throws SQLException {
        int base = base(s, mode);
        return switch (base) {
            case FETCH_COLUMN -> s.column(row, args.length == 0 ? start : (int) s.ctx.coreHost().toLong(args[0]));
            case FETCH_OBJ -> object(s, row, start, "stdClass", null, false);
            case FETCH_CLASS -> {
                String type = args.length == 0 ? "stdClass" : s.ctx.string(args[0]);
                if ((mode & FETCH_CLASSTYPE) != 0) {
                    type = s.ctx.string(s.column(row, start++));
                    if (s.ctx.classRuntime.lookup(type, true) == null) type = "stdClass";
                }
                if ((mode & FETCH_SERIALIZE) != 0) yield serialized(s, row, start, type);
                yield object(s, row, start, type, ctorArgs(s, args), (mode & FETCH_PROPS_LATE) != 0);
            }
            case FETCH_INTO -> {
                if (args.length == 0 || !(args[0] instanceof B1Object target))
                    throw s.ctx.error("TypeError", "PDO::FETCH_INTO requires an object");
                properties(s, target, row, start);
                yield B1Object.retain(target);
            }
            case FETCH_BOUND -> true;
            case FETCH_FUNC -> s.ctx.callInternal(args[0], Arrays.copyOfRange(row, start, row.length));
            case FETCH_KEY_PAIR -> {
                checkPair(row);
                yield new B1Array(1).put(s.ctx, pairKey(s, row[0]), row[1]);
            }
            case FETCH_LAZY -> s.lazy();
            default -> array(s, row, start, base);
        };
    }

    private static Object pairKey(B1PdoStatement s, Object raw) {
        if (raw instanceof Long || raw instanceof B1Bytes) return raw;
        return B1Bytes.wrap(s.ctx.stringBytes(raw));
    }

    private static void checkPair(Object[] row) throws SQLException {
        if (row.length != 2) throw new SQLException("PDO::FETCH_KEY_PAIR fetch mode requires the result set to contain exactly 2 columns.", "HY000");
    }

    private static B1Array ctorArgs(B1PdoStatement s, Object[] args) {
        if (args.length <= 1 || args[1] == null) return null;
        if (args[1] instanceof B1Array a) return a;
        throw s.ctx.error("TypeError", "Constructor arguments must be an array");
    }

    private static B1Array array(B1PdoStatement s, Object[] row, int start, int mode) {
        B1Array result = new B1Array(row.length);
        for (int i = start; i < row.length; i++) {
            if (mode != FETCH_NUM) {
                String name = s.label(i);
                Object existing = mode == FETCH_NAMED ? result.getOrMissing(s.ctx.arrayKey(name)) : B1Array.MISSING;
                if (existing == B1Array.MISSING) result.put(s.ctx, name, row[i]);
                else if (existing instanceof B1Array values) values.append(s.ctx, row[i]);
                else s.ctx.coreHost().putOwned(result, name, new B1Array(2).append(s.ctx, existing).append(s.ctx, row[i]));
            }
            if (mode == FETCH_NUM) result.append(s.ctx, row[i]);
            if (mode == FETCH_BOTH && result.getLongOrMissing(i) == B1Array.MISSING) result.put(s.ctx, (long) i, row[i]);
        }
        return result;
    }

    static Object object(B1PdoStatement s, Object[] row, int start, String type, B1Array ctorArgs, boolean late) {
        B1Object obj = s.ctx.allocate(s.ctx.folded(type), type);
        try {
            if (!late) properties(s, obj, row, start);
            B1Callable ctor = obj.method(s.ctx, "__construct");
            if (ctor != null) B1Object.release(s.ctx, s.ctx.callInternal(ctor, obj, B1PdoStatement.values(ctorArgs)));
            else if (ctorArgs != null && ctorArgs.size() != 0)
                throw s.ctx.error("ValueError", "Class " + type + " does not have a constructor");
            if (late) properties(s, obj, row, start);
            obj.constructing = false;
            return obj;
        } catch (RuntimeException | Error ex) { B1Object.release(s.ctx, obj); throw ex; }
    }

    private static Object serialized(B1PdoStatement s, Object[] row, int start, String type) throws SQLException {
        B1RequestContext.ClassDef cls = s.ctx.classRuntime.lookup(type, true);
        if (cls == null || !cls.isA("serializable")) throw new SQLException("cannot unserialize class", "HY000");
        B1Object obj = s.ctx.allocate(cls.lower(), cls.name());
        try {
            Object data = s.column(row, start);
            Object result = s.ctx.callInternal(obj.method(s.ctx, "unserialize"), obj,
                    new Object[]{data instanceof B1Bytes || data instanceof String ? data : ""});
            B1Object.release(s.ctx, result);
            properties(s, obj, row, start + 1);
            obj.constructing = false;
            return obj;
        } catch (RuntimeException | Error ex) { B1Object.release(s.ctx, obj); throw ex; }
    }

    private static void properties(B1PdoStatement s, B1Object obj, Object[] row, int start) {
        for (int i = start; i < row.length; i++) {
            String name = s.label(i);
            if (obj.slot(name) >= 0) obj.writeInternal(s.ctx, name, row[i]);
            else obj.write(s.ctx, name, row[i]);
        }
    }
}
