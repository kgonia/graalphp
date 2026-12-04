package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.core.PdoConnection;
import pl.codeloom.php.core.PdoConnection.Error;
import pl.codeloom.php.ir.PhpNumericString;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Properties;
import java.util.function.Consumer;

import static pl.codeloom.php.b1.runtime.B1PdoClasses.*;

/** PDO's connection attributes and error handles. A statement holds a PHP reference to its connection. */
final class B1Pdo implements AutoCloseable, HeldValues {
    private static final byte[] BEGIN_SQL = "BEGIN".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] COMMIT_SQL = "COMMIT".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ROLLBACK_SQL = "ROLLBACK".getBytes(StandardCharsets.US_ASCII);

    final B1RequestContext ctx;
    final PdoConnection db;
    int errmode = ERRMODE_EXCEPTION, fetchMode = FETCH_BOTH, letterCase, nulls;
    boolean stringify, emulate, persistent, buffered = true;
    int stringParam = PARAM_STR_CHAR;
    Object statementClass;
    Error error;

    private B1Pdo(B1RequestContext ctx, PdoConnection db) { this.ctx = ctx; this.db = db; emulate = !db.sqlite; }

    static final Error SUCCESS = new Error("00000", null, null);

    @Override public void heldValues(Consumer<Object> visit) { visit.accept(statementClass); }
    @Override public void close() throws SQLException {
        try {
            db.close();
            ctx.builtins().pdoConnections.remove(db);
        } finally {
            Object drop = statementClass;
            statementClass = null;
            B1Object.release(ctx, drop);
        }
    }

    static Object connection(Args args, B1Object self) {
        B1RequestContext ctx = args.ctx();
        String method = args.fn().name;
        if (method.equals("getAvailableDrivers")) return drivers(ctx);
        if (method.equals("__construct") || method.equals("connect")) return open(args, self);
        if (!(self instanceof B1InternalObject obj && obj.internal() instanceof B1Pdo link))
            throw ctx.error("Error", "PDO object is not initialized, constructor was not called");
        if (method.equals("errorCode")) return code(link.error);
        if (method.equals("errorInfo")) return info(ctx, link.error);
        link.error = SUCCESS;
        try {
            return switch (method) {
                case "prepare", "query" -> link.prepare(obj, args, method.equals("query"));
                case "exec" -> link.db.exec(nonempty(args));
                case "quote" -> link.quote(args);
                case "lastInsertId" -> link.db.lastInsertId();
                case "beginTransaction", "commit", "rollBack" -> link.transaction(method);
                case "inTransaction" -> link.db.inTransaction();
                case "getAttribute" -> link.attribute(args.integer(0, 0), args);
                case "setAttribute" -> link.setAttribute(args.integer(0, 0), args.get(1));
                default -> throw new IllegalStateException(method);
            };
        } catch (SQLException ex) {
            link.error = Error.from(ex);
            return link.failure(args.fn().display, link.error);
        }
    }

    static B1Array drivers(B1RequestContext ctx) { return new B1Array(2).append(ctx, "sqlite").append(ctx, "mysql"); }

    private static Object open(Args args, B1Object self) {
        B1RequestContext ctx = args.ctx();
        String dsn = args.string(0);
        if (!dsn.contains(":")) throw ctx.error("PDOException", args.fn().display + "(): Argument #1 ($dsn) must be a valid data source name");
        if (!dsn.startsWith("mysql:") && !dsn.startsWith("sqlite:")) throw ctx.error("PDOException", "could not find driver");
        String user = args.get(1) == null ? "" : args.string(1);
        String password = args.get(2) == null ? "" : args.string(2);
        B1Array suppliedOpts = args.nullableArray(3);
        B1Array opts = suppliedOpts == null ? new B1Array(0) : suppliedOpts;
        boolean sqlite = dsn.startsWith("sqlite:");
        if (sqlite) {
            String filename = dsn.substring(7);
            if (!filename.isEmpty() && !filename.equals(":memory:")) {
                if (filename.indexOf('\0') >= 0) throw ctx.error("ValueError",
                        args.fn().display + "(): Argument #1 ($dsn) must not contain any null bytes");
                try {
                    filename = ctx.coreHost().files().file(filename).absolute().path();
                } catch (IllegalArgumentException | SecurityException ex) {
                    if (suppliedOpts == null) B1Object.release(ctx, opts);
                    throw connectException(ctx, new Error("HY000", 14, "unable to open database file"));
                }
            }
            dsn = "sqlite:" + filename;
        }
        boolean factory = args.fn().isStatic;
        if (!factory && ((B1InternalObject) self).internal() != null) {
            if (suppliedOpts == null) B1Object.release(ctx, opts);
            throw ctx.error("Error", "PDO object is already initialized");
        }
        B1Pdo link = null;
        try {
            Properties properties = new Properties();
            if (sqlite) {
                Object flags = opts.get((long) SQLITE_ATTR_OPEN_FLAGS);
                if (flags != null) properties.setProperty("open_mode", ctx.string(flags));
                properties.setProperty("busy_timeout", "60000");
            } else {
                properties.setProperty("allowLocalInfile", Boolean.toString(B1RequestContext.truth(opts.get((long) MYSQL_ATTR_LOCAL_INFILE))));
                Object multi = opts.get((long) MYSQL_ATTR_MULTI_STATEMENTS);
                properties.setProperty("allowMultiQueries", Boolean.toString(multi == null || B1RequestContext.truth(multi)));
                properties.setProperty("tinyInt1isBit", "false");
                properties.setProperty("yearIsDateType", "false");
                properties.setProperty("useAffectedRows", Boolean.toString(!B1RequestContext.truth(opts.get((long) MYSQL_ATTR_FOUND_ROWS))));
                Object timeout = opts.get((long) ATTR_TIMEOUT);
                if (timeout != null) properties.setProperty("connectTimeout", Long.toString(ctx.coreHost().toLong(timeout) * 1000));
            }
            try {
                link = new B1Pdo(ctx, PdoConnection.open(dsn, user, password, properties));
                ctx.builtins().pdoConnections.add(link.db);
                if (!sqlite && opts.get((long) MYSQL_ATTR_INIT_COMMAND) != null) {
                    link.db.exec(ctx.stringBytes(opts.get((long) MYSQL_ATTR_INIT_COMMAND)));
                }
            } catch (SQLException sql) {
                if (link != null) {
                    try { link.close(); } catch (SQLException close) { sql.addSuppressed(close); }
                    link = null;
                }
                throw connectException(ctx, Error.from(sql));
            }
            link.persistent = B1RequestContext.truth(opts.get((long) ATTR_PERSISTENT));
            for (int i = 0; i < opts.size(); i++) {
                if (opts.keyAt(i) instanceof Long key) link.setAttribute(key.intValue(), opts.valueAt(i));
            }
            if (factory) return ctx.allocateInternal(sqlite ? "Pdo\\Sqlite" : "Pdo\\Mysql", link);
            ((B1InternalObject) self).setInternal(link);
            return null;
        } catch (SQLException | RuntimeException ex) {
            if (link != null) try { link.close(); } catch (SQLException close) { ex.addSuppressed(close); }
            if (ex instanceof SQLException sql) throw exception(ctx, Error.from(sql));
            throw (RuntimeException) ex;
        } finally {
            if (suppliedOpts == null) B1Object.release(ctx, opts);
        }
    }

    private static byte[] nonempty(Args args) {
        byte[] sql = args.bytes(0);
        if (sql.length == 0) throw args.ctx().error("ValueError", args.fn().display + "(): Argument #1 ($"
                + args.fn().paramName(0) + ") must not be empty");
        return sql;
    }

    private Object prepare(B1InternalObject owner, Args args, boolean query) throws SQLException {
        byte[] sql = nonempty(args);
        Object spec = statementClass;
        if (!query && args.count() > 1) {
            Object value = args.array(1).get((long) ATTR_STATEMENT_CLASS);
            if (value != null) spec = value;
        }
        B1InternalObject statement = B1PdoStatement.create(ctx, owner, this, sql, spec);
        boolean success = false;
        try {
            B1PdoStatement state = (B1PdoStatement) statement.internal();
            if (query) {
                if (args.get(1) != null) state.setMode(args.integer(1, FETCH_DEFAULT), args.tail(2), args.fn().display);
                state.execute();
            }
            B1Callable ctor = statement.method(ctx, "__construct");
            B1Array ctorArgs = spec instanceof B1Array arr ? (B1Array) arr.get(1L) : null;
            if (ctor != null) B1Object.release(ctx, ctx.callInternal(ctor, statement, B1PdoStatement.values(ctorArgs)));
            else if (ctorArgs != null) throw ctx.error("Error", "User-supplied statement does not accept constructor arguments");
            success = true;
            return statement;
        } finally { if (!success) B1Object.release(ctx, statement); }
    }

    private boolean transaction(String method) throws SQLException {
        boolean begin = method.equals("beginTransaction");
        if (db.inTransaction() == begin) throw ctx.error("PDOException",
                begin ? "There is already an active transaction" : "There is no active transaction");
        db.exec(begin ? BEGIN_SQL : method.equals("commit") ? COMMIT_SQL : ROLLBACK_SQL);
        return true;
    }

    private Object quote(Args args) {
        byte[] bytes = args.bytes(0);
        String input = new String(bytes, StandardCharsets.ISO_8859_1);
        if (db.sqlite && input.indexOf(0) >= 0) throw ctx.error("PDOException", "SQLite PDO::quote does not support null bytes");
        int type = args.integer(1, PARAM_STR);
        String escaped = db.sqlite || db.noBackslashEscapes() ? input.replace("'", "''") : input.replace("\\", "\\\\")
                .replace("\0", "\\0").replace("\n", "\\n").replace("\r", "\\r").replace("'", "\\'")
                .replace("\"", "\\\"").replace("\u001a", "\\Z");
        String prefix = db.sqlite ? "" : type == PARAM_LOB ? "_binary" : ((type & PARAM_STR_NATL) != 0 || (type & PARAM_STR_CHAR) == 0 && stringParam == PARAM_STR_NATL) ? "N" : "";
        return B1Bytes.wrap((prefix + "'" + escaped + "'").getBytes(StandardCharsets.ISO_8859_1));
    }

    private Object attribute(int id, Args args) throws SQLException {
        return switch (id) {
            case ATTR_ERRMODE -> (long) errmode;
            case ATTR_DEFAULT_FETCH_MODE -> (long) fetchMode;
            case ATTR_DRIVER_NAME -> db.sqlite ? "sqlite" : "mysql";
            case ATTR_CASE -> (long) letterCase;
            case ATTR_ORACLE_NULLS -> (long) nulls;
            case ATTR_STRINGIFY_FETCHES -> stringify;
            case ATTR_PERSISTENT -> persistent;
            case ATTR_SERVER_VERSION -> db.serverVersion();
            case ATTR_SERVER_INFO -> db.sqlite ? unsupportedAttribute(args) : db.serverInfo();
            case ATTR_DEFAULT_STR_PARAM -> db.sqlite ? unsupportedAttribute(args) : (long) stringParam;
            case MYSQL_ATTR_USE_BUFFERED_QUERY -> db.sqlite ? unsupportedAttribute(args) : buffered;
            case ATTR_CLIENT_VERSION -> db.clientVersion();
            case ATTR_STATEMENT_CLASS -> statementClass == null ? new B1Array(1).append(ctx, "PDOStatement")
                    : B1Object.retain(statementClass);
            case ATTR_AUTOCOMMIT -> db.sqlite ? unsupportedAttribute(args) : db.autoCommit();
            case ATTR_CONNECTION_STATUS -> db.sqlite ? unsupportedAttribute(args) : db.connectionStatus();
            case ATTR_EMULATE_PREPARES -> db.sqlite ? unsupportedAttribute(args) : emulate;
            default -> unsupportedAttribute(args);
        };
    }

    private Object unsupportedAttribute(Args args) {
        error = new Error("IM001", 0, "driver does not support that attribute");
        return failure(args.fn().display, error);
    }

    private boolean setAttribute(int id, Object val) throws SQLException {
        switch (id) {
            case ATTR_ERRMODE -> errmode = range(val, 0, 2, "Error mode must be one of the PDO::ERRMODE_* constants");
            case ATTR_CASE -> letterCase = range(val, 0, 2, "Case folding mode must be one of the PDO::CASE_* constants");
            case ATTR_ORACLE_NULLS -> nulls = range(val, 0, 2, "PDO::ATTR_ORACLE_NULLS must be one of the PDO::NULL_* constants");
            case ATTR_DEFAULT_FETCH_MODE -> {
                int mode = (int) longAttribute(val);
                if (mode == FETCH_DEFAULT) throw ctx.error("ValueError",
                        "PDO::setAttribute(): Argument #2 ($value) Fetch mode must be a bitmask of PDO::FETCH_* constants");
                fetchMode = mode;
            }
            case ATTR_STRINGIFY_FETCHES -> stringify = boolAttribute(val);
            case ATTR_STATEMENT_CLASS -> {
                B1PdoStatement.statementType(ctx, val);
                Object old = statementClass;
                statementClass = B1Object.retain(val);
                B1Object.release(ctx, old);
            }
            case ATTR_TIMEOUT -> {
                long seconds = longAttribute(val);
                if (!db.sqlite) return false;
                db.timeout(seconds);
            }
            case ATTR_AUTOCOMMIT -> {
                boolean enabled = boolAttribute(val);
                if (db.sqlite) return false;
                db.autoCommit(enabled);
            }
            case ATTR_DEFAULT_STR_PARAM -> {
                int mode = (int) longAttribute(val);
                if (db.sqlite) return false;
                stringParam = mode;
            }
            case MYSQL_ATTR_USE_BUFFERED_QUERY -> {
                boolean enabled = boolAttribute(val);
                if (db.sqlite) return false;
                buffered = enabled;
            }
            case ATTR_EMULATE_PREPARES -> {
                boolean enabled = boolAttribute(val);
                if (db.sqlite) return false;
                emulate = enabled;
            }
            default -> { return false; }
        }
        return true;
    }

    private long longAttribute(Object val) {
        if (val instanceof Long n) return n;
        if (val instanceof Boolean b) return b ? 1L : 0L;
        if (val instanceof B1Bytes || val instanceof String) {
            Number parsed = PhpNumericString.parse(ctx.coreHost().bytes(val), false);
            if (parsed instanceof Long n) return n;
        }
        throw ctx.error("TypeError", "Attribute value must be of type int for selected attribute, "
                + CoreArgs.typeName(ctx.coreHost(), val) + " given");
    }

    private boolean boolAttribute(Object val) {
        if (val instanceof Boolean b) return b;
        if (val instanceof Long n) return n != 0;
        throw ctx.error("TypeError", "Attribute value must be of type bool for selected attribute, "
                + CoreArgs.typeName(ctx.coreHost(), val) + " given");
    }

    private int range(Object val, int min, int max, String message) {
        long n = longAttribute(val);
        if (n < min || n > max) throw ctx.error("ValueError", "PDO::setAttribute(): Argument #2 ($value) " + message);
        return (int) n;
    }

    static Object code(Error e) { return e == null ? null : e.state(); }
    static B1Array info(B1RequestContext ctx, Error e) {
        return new B1Array(3).append(ctx, e == null ? "" : e.state())
                .append(ctx, e == null || e.number() == null ? null : e.number().longValue())
                .append(ctx, e == null ? null : e.detail());
    }
    static B1Thrown exception(B1RequestContext ctx, Error e) {
        B1Thrown thrown = ctx.error("PDOException", e.message());
        thrown.exception.writeInternal(ctx, "code", e.state());
        B1Array details = e.number() != null && e.number() == 0
                ? new B1Array(2).append(ctx, e.state()).append(ctx, 0L) : info(ctx, e);
        try { thrown.exception.writeInternal(ctx, "errorInfo", details); }
        finally { B1Object.release(ctx, details); }
        return thrown;
    }
    static B1Thrown connectException(B1RequestContext ctx, Error e) {
        long errno = e.number() == null ? 0L : e.number().longValue();
        Error normalized = new Error("HY000", (int) errno, e.detail());
        B1Thrown thrown = ctx.error("PDOException", normalized.connectMessage());
        thrown.exception.writeInternal(ctx, "code", errno);
        B1Array details = info(ctx, normalized);
        try { thrown.exception.writeInternal(ctx, "errorInfo", details); }
        finally { B1Object.release(ctx, details); }
        return thrown;
    }
    boolean failure(String method, Error e) {
        if (errmode == ERRMODE_EXCEPTION) throw exception(ctx, e);
        if (errmode == ERRMODE_WARNING || "IM001".equals(e.state()))
            ctx.diagnostic("Warning", method + "(): " + e.message());
        return false;
    }
}
