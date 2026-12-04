package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.Ascii;
import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.core.PdoConnection.Error;
import pl.codeloom.php.core.PdoCursor;
import pl.codeloom.php.core.PhpResource;
import pl.codeloom.php.core.PhpStream;
import pl.codeloom.php.core.StreamCore;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

import static pl.codeloom.php.b1.runtime.B1PdoClasses.*;

final class B1PdoStatement implements AutoCloseable, HeldValues {
    private record Binding(Object value, int type) {}
    final B1RequestContext ctx;
    final B1Pdo link;
    final PdoCursor cursor;
    final byte[] sql;
    final B1InternalObject owner;
    private final B1InternalObject self;
    B1PdoRow lazyRow;
    Object[] currentRow;
    private final Map<Object, Binding> parameters = new LinkedHashMap<>();
    private final Map<Object, Binding> columns = new LinkedHashMap<>();
    private Error error;
    int mode;
    Object[] modeArgs = {};
    private boolean executed;

    private B1PdoStatement(B1RequestContext ctx, B1InternalObject self, B1InternalObject owner, B1Pdo link, byte[] sql) throws SQLException {
        this.ctx = ctx;
        this.self = self;
        this.link = link;
        this.sql = sql;
        cursor = new PdoCursor(link.db, sql, link.emulate, link.buffered);
        this.owner = (B1InternalObject) B1Object.retain(owner);
        mode = link.fetchMode;
    }

    static B1RequestContext.ClassDef statementType(B1RequestContext ctx, Object spec) {
        if (spec == null) return ctx.classDefinition("pdostatement");
        if (spec instanceof B1Array arr && arr.get(0L) != null) {
            String name = ctx.string(arr.get(0L));
            B1RequestContext.ClassDef cls = ctx.classRuntime.lookup(name, true);
            if (cls != null && cls.isA("pdostatement") && (arr.get(1L) == null || arr.get(1L) instanceof B1Array)) {
                B1Callable ctor = cls.method(ctx, "__construct");
                if (ctor != null && ctor.visibility == 1) throw ctx.error("TypeError", "User-supplied statement class cannot have a public constructor");
                return cls;
            }
        }
        throw ctx.error("TypeError", "PDO::ATTR_STATEMENT_CLASS must be an array with a PDOStatement subclass name and optional constructor arguments");
    }

    static B1InternalObject create(B1RequestContext ctx, B1InternalObject owner, B1Pdo link, byte[] sql, Object spec)
            throws SQLException {
        B1RequestContext.ClassDef type = statementType(ctx, spec);
        B1InternalObject obj = (B1InternalObject) ctx.allocate(type.lower(), type.name());
        try {
            byte[] ownedSql = sql.clone();
            B1PdoStatement state = new B1PdoStatement(ctx, obj, owner, link, ownedSql);
            obj.setInternal(state);
            obj.serialReplace(ctx, "queryString", B1Bytes.wrap(ownedSql));
            return obj;
        } catch (SQLException | RuntimeException | java.lang.Error ex) {
            B1Object.release(ctx, obj);
            throw ex;
        }
    }

    static Object[] values(B1Array array) {
        Object[] values = new Object[array == null ? 0 : array.size()];
        for (int i = 0; i < values.length; i++) values[i] = array.valueAt(i);
        return values;
    }

    @Override public void heldValues(Consumer<Object> visit) {
        visit.accept(owner);
        for (Binding b : parameters.values()) visit.accept(b.value);
        for (Binding b : columns.values()) visit.accept(b.value);
        for (Object arg : modeArgs) visit.accept(arg);
    }

    private Throwable clear(Map<Object, Binding> bindings, Throwable pending) {
        Binding[] drop = bindings.values().toArray(Binding[]::new);
        bindings.clear();
        for (Binding b : drop) pending = B1Thrown.released(ctx, b.value, pending);
        return pending;
    }

    @Override public void close() throws SQLException {
        try { cursor.close(); }
        finally {
            Throwable pending = clear(columns, clear(parameters, null));
            pending = B1Module.release(ctx, modeArgs, pending);
            B1Thrown.propagate(B1Thrown.released(ctx, owner, pending));
        }
    }

    static Object method(Args args, B1Object self) {
        if (!(self instanceof B1InternalObject obj && obj.internal() instanceof B1PdoStatement st))
            throw args.ctx().error("Error", "PDO object is uninitialized");
        String method = args.fn().name;
        if (method.equals("errorCode")) return B1Pdo.code(st.error);
        if (method.equals("errorInfo")) return B1Pdo.info(st.ctx, st.error);
        try {
            return st.operation(args, obj);
        } catch (SQLException ex) {
            st.error = Error.from(ex);
            return st.link.failure(args.fn().display, st.error);
        }
    }

    private Object operation(Args a, B1InternalObject self) throws SQLException {
        switch (a.fn().name) {
            case "execute" -> {
                B1Array supplied = a.nullableArray(0);
                if (supplied != null) {
                    B1Thrown.propagate(clear(parameters, null));
                    for (int i = 0; i < supplied.size(); i++) {
                        Object key = supplied.keyAt(i);
                        bind(parameters, key instanceof Long ? key : named(ctx.string(key)), supplied.valueAt(i), PARAM_STR);
                    }
                }
                execute();
                return true;
            }
            case "bindValue", "bindParam", "bindColumn" -> {
                boolean column = a.fn().name.equals("bindColumn");
                Object key = a.get(0);
                if (key instanceof Long n) {
                    if (n < 1) throw ctx.error("ValueError", a.fn().display + "(): Argument #1 ($" + a.fn().paramName(0)
                            + ") must be greater than or equal to 1");
                    key = n - 1;
                } else key = column ? ctx.string(key) : named(ctx.string(key));
                int type = a.integer(2, PARAM_STR);
                Object value = a.fn().name.equals("bindValue") ? a.get(1) : a.raw(1);
                Object plain = value instanceof B1Ref ref ? ref.get() : value;
                Object converted = plain;
                if ((type & 0xffff) == PARAM_STR && plain != null && a.integer(3, 0) <= 0)
                    converted = B1Bytes.wrap(ctx.stringBytes(plain));
                else if (type == PARAM_INT && plain instanceof Boolean b) converted = b ? 1L : 0L;
                else if (type == PARAM_BOOL && plain instanceof Long n) converted = n != 0;
                if (value instanceof B1Ref ref) ref.set(ctx, converted);
                else value = converted;
                bind(column ? columns : parameters, key, value, type);
                return true;
            }
            case "fetch" -> {
                a.integer(1, FETCH_ORI_NEXT);
                a.integer(2, 0);
                return B1PdoFetch.one(this, a.integer(0, FETCH_DEFAULT), modeArgs);
            }
            case "fetchAll" -> { return B1PdoFetch.all(this, a.integer(0, FETCH_DEFAULT), a.tail(1)); }
            case "fetchColumn" -> {
                int col = a.integer(0, 0);
                Object[] row = next();
                return row == null ? false : column(row, col);
            }
            case "fetchObject" -> {
                String type = a.get(0) == null ? "stdClass" : a.string(0);
                B1Array ctorArgs = a.count() > 1 ? a.nullableArray(1) : null;
                Object[] row = next();
                return row == null ? false : B1PdoFetch.object(this, row, 0, type, ctorArgs, false);
            }
            case "rowCount" -> { return cursor.rowCount(); }
            case "columnCount" -> { return (long) cursor.names().length; }
            case "getColumnMeta" -> { return metadata(a.integer(0, 0)); }
            case "setFetchMode" -> {
                setMode(a.integer(0, FETCH_DEFAULT), a.tail(1), a.fn().display);
                return true;
            }
            case "closeCursor" -> { cursor.closeCursor(); currentRow = null; return true; }
            case "getIterator" -> { return B1PdoIterator.create(ctx, self, this); }
            case "debugDumpParams" -> { dump(); return null; }
            case "setAttribute" -> { error = B1Pdo.SUCCESS; return false; }
            case "getAttribute" -> {
                if (link.db.sqlite && a.integer(0, 0) == SQLITE_ATTR_READONLY_STATEMENT) {
                    return cursor.sqliteReadOnly();
                }
                error = new Error("IM001", 0, "driver doesn't support getting that attribute");
                return link.failure(a.fn().display, error);
            }
            case "nextRowset" -> {
                if (!link.db.sqlite) return cursor.nextRowset();
                error = new Error("IM001", 0, "driver does not support multiple rowsets");
                return link.failure(a.fn().display, error);
            }
            default -> throw new IllegalStateException(a.fn().name);
        }
    }

    private static String named(String key) { return key.startsWith(":") ? key : ":" + key; }
    private void bind(Map<Object, Binding> target, Object key, Object val, int type) {
        Binding previous = target.put(key, new Binding(B1Object.retain(val), type));
        if (previous != null) B1Object.release(ctx, previous.value);
    }

    void execute() throws SQLException {
        currentRow = null;
        cursor.resetBindings();
        for (Map.Entry<Object, Binding> entry : parameters.entrySet()) {
            Binding binding = entry.getValue();
            Object value = binding.value instanceof B1Ref ref ? ref.get() : binding.value;
            Object sqlValue = null;
            if (value != null && (binding.type & 0xffff) != PARAM_NULL) {
                switch (binding.type & 0xffff) {
                    case PARAM_INT -> {
                        sqlValue = ctx.coreHost().toLong(value);
                        if (binding.value instanceof B1Ref ref) ref.set(ctx, sqlValue);
                    }
                    case PARAM_BOOL -> {
                        sqlValue = link.db.sqlite ? ctx.coreHost().toLong(value) : B1RequestContext.truth(value) ? 1L : 0L;
                        if (binding.value instanceof B1Ref ref) ref.set(ctx, sqlValue);
                    }
                    case PARAM_LOB -> {
                        byte[] bytes;
                        if (value instanceof PhpResource res && !res.isClosed() && res.getHandle() instanceof PhpStream stream) {
                            bytes = stream.readAll(-1);
                            StreamCore.reported(ctx.coreHost(), "PDOStatement::execute", stream);
                        } else {
                            bytes = ctx.stringBytes(value);
                        }
                        if (binding.value instanceof B1Ref ref) ref.set(ctx, B1Bytes.of(bytes));
                        sqlValue = new PdoCursor.Lob(bytes);
                    }
                    default -> {
                        byte[] bytes = ctx.stringBytes(value);
                        if (binding.value instanceof B1Ref ref && !(value instanceof B1Bytes)) {
                            ref.set(ctx, B1Bytes.of(bytes));
                        }
                        sqlValue = bytes;
                    }
                }
            }
            cursor.bind(entry.getKey(), sqlValue);
        }
        cursor.execute();
        executed = true;
        error = B1Pdo.SUCCESS;
    }

    Object lazy() {
        if (lazyRow != null) return B1Object.retain(lazyRow);
        lazyRow = new B1PdoRow(ctx, self, this);
        return lazyRow;
    }

    Object[] next() throws SQLException {
        error = B1Pdo.SUCCESS;
        Object[] row = cursor.next();
        currentRow = row;
        if (row == null) return null;
        for (int i = 0; i < row.length; i++) {
            Object value = row[i];
            if (value instanceof byte[] bytes) value = B1Bytes.wrap(bytes);
            else if (value instanceof String text) value = B1Bytes.ofUtf8(text);
            else if (value != null && !(value instanceof Long || value instanceof Double)) value = B1Bytes.ofUtf8(value.toString());
            if (value != null && link.stringify) value = B1Bytes.wrap(ctx.stringBytes(value));
            if (link.nulls == NULL_EMPTY_STRING && value instanceof B1Bytes b && b.length() == 0) value = null;
            else if (link.nulls == NULL_TO_STRING && value == null) value = "";
            row[i] = value;
            bound(columns.get((long) i), value);
            bound(columns.get(label(i)), value);
        }
        return row;
    }

    private void bound(Binding binding, Object value) {
        if (binding == null || !(binding.value instanceof B1Ref ref)) return;
        if (value == null) {
            ref.set(ctx, null);
            return;
        }
        switch (binding.type & 0xffff) {
            case PARAM_INT -> ref.set(ctx, ctx.coreHost().toLong(value));
            case PARAM_BOOL -> ref.set(ctx, B1RequestContext.truth(value));
            case PARAM_STR -> ref.set(ctx, B1Bytes.wrap(ctx.stringBytes(value)));
            case PARAM_NULL -> ref.set(ctx, null);
            case PARAM_LOB -> B1Module.assign(ctx, ref, StreamCore.memoryStream(ctx.coreHost(), ctx.stringBytes(value)));
            default -> ref.set(ctx, value);
        }
    }

    String label(int i) {
        String name = cursor.names()[i];
        return switch (link.letterCase) {
            case CASE_LOWER -> Ascii.lower(name);
            case CASE_UPPER -> Ascii.upper(name);
            default -> name;
        };
    }

    Object column(Object[] row, int i) {
        if (i < 0) throw ctx.error("ValueError", "Column index must be greater than or equal to 0");
        if (i >= row.length) throw ctx.error("ValueError", "Invalid column index");
        return row[i];
    }

    void setMode(int wanted, Object[] args, String method) {
        int base = B1PdoFetch.base(this, wanted);
        int modeArg = method.equals("PDO::query") ? 2 : 1;
        B1PdoFetch.validate(this, wanted, method, modeArg, false);
        boolean classFromRow = base == FETCH_CLASS && (wanted & FETCH_CLASSTYPE) != 0;
        int min = base == FETCH_COLUMN || base == FETCH_INTO || base == FETCH_CLASS && !classFromRow ? 1 : 0;
        int max = base == FETCH_CLASS && !classFromRow ? 2 : min;
        if (args.length < min || args.length > max) {
            String limit = min == max ? "exactly" : args.length < min ? "at least" : "at most";
            int expected = modeArg + (args.length < min ? min : max);
            throw ctx.error("ArgumentCountError", method + "() expects " + limit + " " + expected
                    + " arguments for the fetch mode provided, " + (modeArg + args.length) + " given");
        }
        if (base == FETCH_COLUMN) B1PdoFetch.columnIndex(this, method, args[0], modeArg + 1);
        if (base == FETCH_CLASS && !classFromRow) B1PdoFetch.checkClass(this, args, method, modeArg + 1);
        if (base == FETCH_INTO && !(args[0] instanceof B1Object))
            throw ctx.error("TypeError", method + "(): Argument #2 must be of type object");
        Object[] old = modeArgs;
        modeArgs = B1Module.hold(args);
        mode = wanted == FETCH_DEFAULT ? link.fetchMode : wanted;
        B1Thrown.propagate(B1Module.release(ctx, old, null));
    }

    private Object metadata(int i) throws SQLException {
        PdoCursor.Column col = cursor.metadata(i);
        if (col == null) return false;
        B1Array result = new B1Array(8).put(ctx, "native_type", col.nativeType()).put(ctx, "pdo_type", (long) col.paramType());
        if (col.declared() != null) result.put(ctx, "sqlite:decl_type", col.declared());
        if (link.db.sqlite && col.table() != null && !col.table().isEmpty()) result.put(ctx, "table", col.table());
        B1Array flags = new B1Array(1);
        for (String flag : col.flags()) flags.append(ctx, flag);
        ctx.coreHost().putOwned(result, "flags", flags);
        if (!link.db.sqlite) result.put(ctx, "table", col.table());
        return result.put(ctx, "name", label(i)).put(ctx, "len", col.length()).put(ctx, "precision", col.precision());
    }

    private void dump() {
        ctx.echo("SQL: [" + sql.length + "] ");
        ctx.echo(B1Bytes.of(sql));
        ctx.echo("\nParams:  " + parameters.size() + "\n");
        for (Map.Entry<Object, Binding> entry : parameters.entrySet()) {
            Object key = entry.getKey();
            String name = key instanceof String str ? str : "";
            int length = name.getBytes(StandardCharsets.UTF_8).length;
            String index = key instanceof Long ? key.toString() : Integer.toString(executed ? cursor.parameters.indexOf(name) : -1);
            ctx.echo(key instanceof Long ? "Key: Position #" + key + ":\n" : "Key: Name: [" + length + "] " + name + "\n");
            ctx.echo("paramno=" + index + "\nname=[" + length + "] \"" + name + "\"\nis_param=1\nparam_type="
                    + entry.getValue().type + "\n");
        }
    }
}
