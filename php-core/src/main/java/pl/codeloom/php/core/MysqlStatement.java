package pl.codeloom.php.core;

import java.util.List;

/**
 * ext/mysqli's prepared statements over mysqlnd's MYSQLND_STMT (ext/mysqlnd/mysqlnd_ps.c, mysqlnd_ps_codec.c): the
 * statement's state machine (initialized, prepared, executed, waiting for use/store, stored, fetching), its own
 * upsert status and error info beside the connection's, the parameter bindings converted per their type letters at
 * each execution, and the binary-protocol result read into bound variables, stored, or as a mysqli_result.
 */
public final class MysqlStatement {
    private MysqlStatement() {
    }

    /** MYSQLND_STMT_* states. */
    static final int INITTED = 1, PREPARED = 2, EXECUTED = 3, WAITING_USE_OR_STORE = 4, USE_OR_STORE_CALLED = 5,
            USER_FETCHING = 6;
    static final String NOT_PREPARED = "Statement not prepared";

    /**
     * A mysqli_stmt's state (MY_STMT with its MYSQLND_STMT). Freeing the object closes the statement and gives up
     * its bound variables.
     */
    public static final class Stmt implements AutoCloseable {
        final MysqlCore.Link link;
        final PhpHost host;
        /** The mysqli_stmt object (not counted), null once freed. */
        Object object;
        /** MYSQLI_STATUS_*: INITIALIZED after mysqli_stmt_init(), VALID once prepared; 0 once closed. */
        int status;
        int state = INITTED;
        long id;
        int paramCount;
        int fieldCount;
        MysqlWire.Field[] fields = new MysqlWire.Field[0];
        final MysqlCore.Errors errors = new MysqlCore.Errors();
        long affectedRows;
        long insertId;
        int warnings;
        int serverStatus;
        /** The query, kept for MYSQLI_REPORT_INDEX's message when that was on at prepare time. */
        byte[] query;
        /** The bound parameters (owned references or values), their MYSQL_TYPE_*s, and which got long data. */
        Object[] params;
        int[] types;
        boolean[] blobUsed;
        /** The variables bound for the result's columns (owned references). */
        Object[] results;
        /** The executed statement's result set, while it waits for use or store. */
        MysqlWire.ResultSet pending;
        /** The result rows are fetched from (unbuffered, or stored by mysqli_stmt_store_result()). */
        MysqlResult.Result result;
        /**
         * Whether the result set's metadata is kept (stmt->result->meta): read at prepare and by each execute that
         * returns rows, freed by mysqli_stmt_free_result() and when an execute starts over.
         */
        boolean metadata;

        Stmt(MysqlCore.Link link, PhpHost host) {
            this.link = link;
            this.host = host;
        }

        /** The object is freed: php_clear_stmt_bind closes the statement (implicitly). */
        @Override
        public void close() {
            object = null;
            if (status != 0) {
                status = 0;
                closeStatement(this);
            }
        }
    }

    // ------------------------------------------------------------------ arguments and properties

    /** An object argument of class mysqli_stmt (zpp "O"), or the TypeError. */
    public static Stmt stmt(PhpHost host, Object value, String function, int position) {
        if (host.internal(value) instanceof Stmt stmt) {
            return stmt;
        }
        throw CoreArgs.typeError(host, function, position, "statement", "mysqli_stmt", value);
    }

    /** MYSQLI_FETCH_RESOURCE_STMT: the statement is still open and at least at the status. */
    static void check(PhpHost host, Object object, Stmt stmt, int status) {
        if (stmt.status == 0) {
            throw host.error("Error", host.className(object) + " object is already closed");
        }
        if (stmt.status < status) {
            throw host.error("Error", host.className(object) + " object is not fully initialized");
        }
    }

    /**
     * The mysqli_stmt properties PHP's read handlers give (mysqli_prop.c's statement entries), written into the
     * object after each operation: an initialized statement shows only its error ones.
     */
    static void refresh(PhpHost host, Stmt stmt) {
        Object object = stmt.object;
        if (object == null || stmt.status == 0) {
            return;
        }
        boolean valid = stmt.status == MysqlCore.VALID;
        if (valid) {
            MysqlCore.set(host, object, "affected_rows", MysqlCore.unsigned(host, stmt.affectedRows));
            MysqlCore.set(host, object, "insert_id", MysqlCore.unsigned(host, stmt.insertId));
            MysqlCore.set(host, object, "num_rows", MysqlCore.unsigned(host, numRows(stmt)));
            MysqlCore.set(host, object, "param_count", (long) stmt.paramCount);
            MysqlCore.set(host, object, "field_count", (long) stmt.fieldCount);
        }
        MysqlCore.set(host, object, "errno", (long) stmt.errors.errno);
        MysqlCore.set(host, object, "error", host.string(MysqlCore.bytes(stmt.errors.message)));
        MysqlCore.set(host, object, "error_list", stmt.errors.toArray(host));
        MysqlCore.set(host, object, "sqlstate", host.string(MysqlCore.bytes(stmt.errors.sqlState())));
        if (valid) {
            MysqlCore.set(host, object, "id", stmt.id);
        }
    }

    /** After a statement operation: its properties and its connection's. */
    private static void done(PhpHost host, Stmt stmt) {
        refresh(host, stmt);
        MysqlCore.refresh(host, stmt.link);
    }

    /** MYSQLI_REPORT_STMT_ERROR. */
    static void report(PhpHost host, Stmt stmt, String function) {
        if ((stmt.link.state.report & MysqlCore.REPORT_ERROR) != 0 && stmt.errors.errno != 0) {
            MysqlCore.raise(host, stmt.link.state, function, stmt.errors.sqlState(), stmt.errors.errno,
                    stmt.errors.message);
        }
    }

    private static void clearErrors(Stmt stmt) {
        stmt.errors.clear();
        stmt.link.errors.clear();
    }

    /** COPY_CLIENT_ERROR: the connection's error into the statement's. */
    private static void copyError(Stmt stmt) {
        MysqlCore.Errors from = stmt.link.errors;
        stmt.errors.set(from.errno, from.sqlState(), from.message);
    }

    // ------------------------------------------------------------------ preparing

    /** mysqli_stmt_init(): a statement to prepare on the link. */
    public static Object init(PhpHost host, Object linkObject, MysqlCore.Link link) {
        MysqlCore.check(host, linkObject, link, MysqlCore.VALID);
        Stmt stmt = new Stmt(link, host);
        stmt.status = MysqlCore.INITIALIZED;
        Object object = host.newInternalObject("mysqli_stmt", stmt);
        stmt.object = object;
        refresh(host, stmt);
        return object;
    }

    /**
     * mysqli_prepare(): a new statement prepared, or false; its error, kept on the connection, is reported as the
     * connection's.
     */
    public static Object prepare(PhpHost host, Object linkObject, MysqlCore.Link link, byte[] query,
                                 String function) {
        MysqlCore.check(host, linkObject, link, MysqlCore.VALID);
        Stmt stmt = new Stmt(link, host);
        try {
            // a new statement has no bindings: nothing a destructor could throw is pending here
            if (!prepare(stmt, query, new Throwable[1])) {
                // mysqli_stmt_close() clears the connection's error: it is kept around it
                MysqlCore.Errors saved = saveErrors(link.errors);
                closeStatement(stmt);
                restoreErrors(link.errors, saved);
                MysqlCore.report(host, link, function);
                return Boolean.FALSE;
            }
            if ((link.state.report & MysqlCore.REPORT_INDEX) != 0 && query.length > 0) {
                stmt.query = query.clone();
            }
            stmt.status = MysqlCore.VALID;
            Object object = host.newInternalObject("mysqli_stmt", stmt);
            stmt.object = object;
            refresh(host, stmt);
            return object;
        } finally {
            MysqlCore.refresh(host, link);
        }
    }

    /**
     * mysqli_stmt_prepare(): prepares (again) a statement made by mysqli_stmt_init(). A destructor's throw from the
     * old statement's bindings is pending, as EG(exception) is in php-src: the new statement is prepared (and
     * reported) all the same, and that throw raised at the end.
     */
    public static boolean prepare(PhpHost host, Object object, Stmt stmt, byte[] query, String function) {
        check(host, object, stmt, MysqlCore.INITIALIZED);
        Throwable[] pending = new Throwable[1];
        boolean ok;
        try {
            ok = prepare(stmt, query, pending);
            if (ok) {
                stmt.status = MysqlCore.VALID;
            } else {
                report(host, stmt, function);
            }
        } catch (RuntimeException | Error e) {
            PhpHost.propagate(host.chained(e, pending[0]));
            throw e;
        } finally {
            done(host, stmt);
        }
        PhpHost.propagate(pending[0]);
        return ok;
    }

    private static MysqlCore.Errors saveErrors(MysqlCore.Errors errors) {
        MysqlCore.Errors saved = new MysqlCore.Errors();
        saved.errno = errors.errno;
        saved.sqlState = errors.sqlState;
        saved.message = errors.message;
        saved.list.addAll(errors.list);
        return saved;
    }

    private static void restoreErrors(MysqlCore.Errors errors, MysqlCore.Errors saved) {
        errors.clear();
        errors.errno = saved.errno;
        errors.sqlState = saved.sqlState;
        errors.message = saved.message;
        errors.list.addAll(saved.list);
    }

    /**
     * mysqlnd_stmt::prepare: COM_STMT_PREPARE; a statement prepared before is replaced by a new one (the old one
     * closed, its bindings gone). A destructor's throw from those bindings is left in pending[0]: php-src
     * (mysqlnd_ps.c's prepare) goes on to prepare the new one with it pending.
     */
    private static boolean prepare(Stmt stmt, byte[] query, Throwable[] pending) {
        MysqlCore.Link link = stmt.link;
        stmt.affectedRows = -1;
        link.affectedRows = -1;
        clearErrors(stmt);
        if (stmt.state > INITTED) {
            pending[0] = closed(stmt);
            reset(stmt);
        }
        List<byte[][]> replies = MysqlCore.send(link, MysqlWire.command(MysqlWire.COM_STMT_PREPARE, query),
                MysqlWire.Reply.PREPARE);
        if (replies == null) {
            copyError(stmt);
            return false;
        }
        Object reply = MysqlWire.prepared(replies.get(0));
        if (reply instanceof MysqlWire.Err err) {
            stmt.errors.set(err);
            link.errors.set(err);
            return false;
        }
        MysqlWire.Prepared prepared = (MysqlWire.Prepared) reply;
        stmt.id = prepared.id();
        link.warnings = prepared.warnings();
        stmt.affectedRows = 0;
        stmt.fieldCount = prepared.fields().length;
        link.fieldCount = stmt.fieldCount;
        stmt.paramCount = prepared.params();
        stmt.fields = prepared.fields();
        stmt.metadata = stmt.fieldCount > 0;
        stmt.state = PREPARED;
        return true;
    }

    /** A statement replaced or closed: back to a fresh, initialized one. */
    private static void reset(Stmt stmt) {
        stmt.state = INITTED;
        stmt.id = 0;
        stmt.paramCount = 0;
        stmt.fieldCount = 0;
        stmt.fields = new MysqlWire.Field[0];
        stmt.affectedRows = 0;
        stmt.insertId = 0;
        stmt.warnings = 0;
        stmt.serverStatus = 0;
        stmt.pending = null;
        stmt.result = null;
    }

    /**
     * mysqlnd_stmt close_on_server: errors cleared (the connection's too), a result still on the line read off it,
     * COM_STMT_CLOSE when the connection is ready; the bindings are given up.
     */
    static void closeStatement(Stmt stmt) {
        PhpHost.propagate(closed(stmt));
    }

    /** {@link #closeStatement}, a destructor's throw from the bindings returned (to raise later) instead of raised. */
    private static Throwable closed(Stmt stmt) {
        MysqlCore.Link link = stmt.link;
        clearErrors(stmt);
        flush(stmt);
        if (stmt.id != 0 && link.connection == MysqlCore.READY && link.transport != null) {
            try {
                link.transport.command(MysqlWire.statement(MysqlWire.COM_STMT_CLOSE, stmt.id), MysqlWire.Reply.NONE);
            } catch (MysqlWire.Gone gone) {
                MysqlCore.lost(link);
            }
        }
        // both bindings go, and the statement is closed, whatever a destructor throws meanwhile
        Object[] params = takeParams(stmt);
        Object[] results = stmt.results;
        stmt.results = null;
        stmt.id = 0;
        return released(stmt.host, results, released(stmt.host, params, null));
    }

    /** The parameter binding taken off the statement (owned by the caller), or null. */
    private static Object[] takeParams(Stmt stmt) {
        Object[] params = stmt.params;
        stmt.params = null;
        stmt.types = null;
        stmt.blobUsed = null;
        return params;
    }

    /** The result binding given up; a destructor's throw returned (to raise later). */
    private static Throwable releasedResults(Stmt stmt) {
        Object[] results = stmt.results;
        stmt.results = null;
        return released(stmt.host, results, null);
    }

    /** Each binding given up; a destructor's throw chained onto the pending one, the rest given up after it. */
    private static Throwable released(PhpHost host, Object[] values, Throwable pending) {
        if (values != null) {
            for (Object value : values) {
                pending = host.releasedBinding(value, pending);
            }
        }
        return pending;
    }

    /** mysqlnd_stmt::flush: a result waiting for use or store, or unbuffered, read to its end. */
    private static void flush(Stmt stmt) {
        if (stmt.id == 0) {
            return;
        }
        if (stmt.state == WAITING_USE_OR_STORE) {
            use(stmt);
            stmt.state = USER_FETCHING;
        }
        if (stmt.result != null) {
            stmt.result.skip();
        }
    }

    // ------------------------------------------------------------------ binding

    /**
     * mysqli_stmt_bind_param(): the types string checked against the variables and the statement, then the
     * variables (by reference) bound; the statement's error, if any, reported after.
     */
    public static boolean bindParam(PhpHost host, Object object, Stmt stmt, byte[] types, Object[] vars,
                                    String function) {
        check(host, object, stmt, MysqlCore.VALID);
        if (types.length == 0) {
            throw CoreArgs.valueError(host, function, 2, "types", "must not be empty");
        }
        if (types.length != vars.length) {
            throw host.error("ArgumentCountError",
                    "The number of elements in the type definition string must match the number of bind variables");
        }
        if (types.length != stmt.paramCount) {
            throw host.error("ArgumentCountError",
                    "The number of variables must match the number of parameters in the prepared statement");
        }
        int[] kinds = new int[types.length];
        RuntimeException invalid = null;
        for (int i = 0; i < types.length && invalid == null; i++) {
            kinds[i] = switch (types[i]) {
                case 'd' -> MysqlWire.TYPE_DOUBLE;
                case 'i' -> MysqlWire.TYPE_LONGLONG;
                case 'b' -> MysqlWire.TYPE_LONG_BLOB;
                case 's' -> MysqlWire.TYPE_VAR_STRING;
                default -> -1;
            };
            if (kinds[i] < 0) {
                invalid = CoreArgs.valueError(host, function, 2, "types",
                        "must only contain the \"b\", \"d\", \"i\", \"s\" type specifiers");
            }
        }
        try {
            boolean bound = invalid == null && bind(stmt, kinds, vars);
            // reported after the binding, whatever happened to it: with the ValueError pending, the report's own
            // exception (MYSQLI_REPORT_STRICT) takes it as previous
            try {
                report(host, stmt, function);
            } catch (RuntimeException | Error e) {
                PhpHost.propagate(host.chained(e, invalid));
            }
            if (invalid != null) {
                throw invalid;
            }
            return bound;
        } finally {
            done(host, stmt);
        }
    }

    /** mysqlnd_stmt::bind_parameters: the previous binding given up, the new one held. */
    private static boolean bind(Stmt stmt, int[] kinds, Object[] vars) {
        Throwable[] thrown = new Throwable[1];
        boolean bound = bind(stmt, kinds, vars, thrown);
        PhpHost.propagate(thrown[0]);
        return bound;
    }

    /** {@link #bind}, a destructor's throw from the previous binding left in thrown[0] (the binding made). */
    private static boolean bind(Stmt stmt, int[] kinds, Object[] vars, Throwable[] thrown) {
        if (stmt.state < PREPARED) {
            stmt.errors.set(MysqlCore.CR_NO_PREPARE_STMT, MysqlCore.UNKNOWN_SQLSTATE, NOT_PREPARED);
            return false;
        }
        clearErrors(stmt);
        if (stmt.paramCount == 0) {
            return true;
        }
        Object[] held = new Object[vars.length];
        for (int i = 0; i < vars.length; i++) {
            held[i] = stmt.host.heldBinding(vars[i]);
        }
        // the new binding is the statement's before the old one's destructors run (php-src binds whatever they throw)
        Object[] old = takeParams(stmt);
        stmt.params = held;
        stmt.types = kinds;
        stmt.blobUsed = new boolean[kinds.length];
        thrown[0] = released(stmt.host, old, null);
        return true;
    }

    /** mysqli_stmt_bind_result(): one variable (by reference) per column. */
    public static boolean bindResult(PhpHost host, Object object, Stmt stmt, Object[] vars) {
        check(host, object, stmt, MysqlCore.VALID);
        if (vars.length != stmt.fieldCount) {
            throw host.error("ArgumentCountError",
                    "Number of bind variables doesn't match number of fields in prepared statement");
        }
        try {
            if (stmt.state < PREPARED) {
                stmt.errors.set(MysqlCore.CR_NO_PREPARE_STMT, MysqlCore.UNKNOWN_SQLSTATE, NOT_PREPARED);
                return false;
            }
            clearErrors(stmt);
            if (stmt.fieldCount == 0) {
                return true;
            }
            Object[] held = new Object[vars.length];
            for (int i = 0; i < vars.length; i++) {
                held[i] = host.heldBinding(vars[i]);
            }
            // the new binding first, then the old one's destructors
            Object[] old = stmt.results;
            stmt.results = held;
            PhpHost.propagate(released(host, old, null));
            return true;
        } finally {
            done(host, stmt);
        }
    }

    /** mysqli_stmt_send_long_data(): a chunk of a "b" parameter's data, sent at once. */
    public static boolean sendLongData(PhpHost host, Object object, Stmt stmt, long param, byte[] data,
                                       String function) {
        check(host, object, stmt, MysqlCore.VALID);
        if (param < 0) {
            throw CoreArgs.valueError(host, function, 2, "param_num", "must be greater than or equal to 0");
        }
        try {
            clearErrors(stmt);
            if (stmt.state < PREPARED) {
                stmt.errors.set(MysqlCore.CR_NO_PREPARE_STMT, MysqlCore.UNKNOWN_SQLSTATE, NOT_PREPARED);
                return false;
            }
            if (stmt.params == null) {
                stmt.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
                return false;
            }
            if (param >= stmt.paramCount) {
                stmt.errors.set(MysqlCore.CR_INVALID_PARAMETER_NO, MysqlCore.UNKNOWN_SQLSTATE,
                        "Invalid parameter number");
                return false;
            }
            if (stmt.types[(int) param] != MysqlWire.TYPE_LONG_BLOB) {
                stmt.errors.set(MysqlCore.CR_INVALID_BUFFER_USE, MysqlCore.UNKNOWN_SQLSTATE,
                        "Can't send long data for non-string/non-binary data types");
                return false;
            }
            MysqlCore.Link link = stmt.link;
            if (link.connection == MysqlCore.READY && link.transport != null) {
                stmt.blobUsed[(int) param] = true;
                try {
                    link.transport.command(MysqlWire.longData(stmt.id, (int) param, data), MysqlWire.Reply.NONE);
                } catch (MysqlWire.Gone gone) {
                    MysqlCore.lost(link);
                    copyError(stmt);
                    return false;
                }
            }
            return true;
        } finally {
            done(host, stmt);
        }
    }

    // ------------------------------------------------------------------ executing

    /**
     * mysqli_stmt_execute(): with a list of values (PHP 8.1), they are bound as strings first; then the statement
     * runs with its bound parameters; its error is reported.
     */
    public static boolean execute(PhpHost host, Object object, Stmt stmt, Object params, String function) {
        check(host, object, stmt, MysqlCore.VALID);
        boolean ok = true;
        Object[] values = null;
        int[] kinds = null;
        if (params != null && !host.isNull(params)) {
            int count = host.size(params);
            for (int at = host.first(params), i = 0; at >= 0; at = host.next(params, at), i++) {
                if (!(host.keyAt(params, at) instanceof Long n) || n != i) {
                    throw CoreArgs.valueError(host, function, 2, "params", "must be a list array");
                }
            }
            if (count != stmt.paramCount) {
                throw CoreArgs.valueError(host, function, 2, "params", "must consist of exactly "
                        + stmt.paramCount + " elements, " + count + " present");
            }
            values = new Object[count];
            kinds = new int[count];
            for (int at = host.first(params), i = 0; at >= 0; at = host.next(params, at), i++) {
                values[i] = host.valueAt(params, at);
                kinds[i] = MysqlWire.TYPE_VAR_STRING;
            }
        }
        // a destructor's throw from the previous binding is pending, as EG(exception) is in php-src: the statement
        // is bound and executed (and reported) all the same, and that throw raised at the end
        Throwable[] pending = new Throwable[1];
        try {
            if (values != null && !bind(stmt, kinds, values, pending)) {
                report(host, stmt, function);
                ok = false;
            }
            if (!execute(stmt)) {
                report(host, stmt, function);
                ok = false;
            }
            // stmt->query is kept only by mysqli_prepare() with MYSQLI_REPORT_INDEX on; printf's "(null)" otherwise
            MysqlCore.reportIndex(host, stmt.link.state, function,
                    stmt.query == null ? MysqlCore.bytes("(null)") : stmt.query, stmt.serverStatus);
        } catch (RuntimeException | Error e) {
            PhpHost.propagate(host.chained(e, pending[0]));
            throw e;
        } finally {
            done(host, stmt);
        }
        PhpHost.propagate(pending[0]);
        return ok;
    }

    /** mysqlnd_stmt::execute: send_execute, then the response's header. */
    private static boolean execute(Stmt stmt) {
        MysqlCore.Link link = stmt.link;
        stmt.affectedRows = -1;
        link.affectedRows = -1;
        if (stmt.state >= PREPARED && stmt.fieldCount > 0) {
            flush(stmt);
            stmt.result = null;
            stmt.pending = null;
            stmt.metadata = false;
            stmt.state = PREPARED;
        } else if (stmt.state < PREPARED) {
            stmt.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
            return false;
        }
        if (stmt.paramCount > 0 && stmt.params == null) {
            stmt.errors.set(MysqlCore.CR_PARAMS_NOT_BOUND, MysqlCore.UNKNOWN_SQLSTATE,
                    "No data supplied for parameters in prepared statement");
            return false;
        }
        byte[] request = request(stmt);
        List<byte[][]> replies = MysqlCore.send(link, request, MysqlWire.Reply.RESULTS);
        if (replies == null) {
            copyError(stmt);
            return false;
        }
        link.replies.clear();
        link.replies.addAll(replies);
        if (!MysqlCore.header(link)) {
            copyError(stmt);
            stmt.affectedRows = link.affectedRows;
            stmt.insertId = 0;
            stmt.warnings = 0;
            stmt.serverStatus = 0;
            stmt.state = PREPARED;
            return false;
        }
        clearErrors(stmt);
        stmt.warnings = link.warnings;
        stmt.affectedRows = link.affectedRows;
        stmt.serverStatus = link.serverStatus;
        stmt.insertId = link.insertId;
        stmt.state = EXECUTED;
        if (!link.lastSelect) {
            stmt.fieldCount = link.fieldCount;
            return true;
        }
        stmt.pending = link.current;
        link.current = null;
        stmt.fields = stmt.pending.fields();
        stmt.fieldCount = stmt.fields.length;
        stmt.metadata = true;
        stmt.state = WAITING_USE_OR_STORE;
        link.owner = stmt;
        return true;
    }

    /**
     * The COM_STMT_EXECUTE packet: each bound parameter converted per its type (mysqlnd_stmt_execute_store_params),
     * a by-reference one read at this moment; "i" sends an int, or a string when the value is past the int
     * range, "d" a float, "s" a string (__toString included), "b" the long data sent before (or "").
     */
    private static byte[] request(Stmt stmt) {
        PhpHost host = stmt.host;
        int count = stmt.paramCount;
        Object[] values = new Object[count];
        int[] types = new int[count];
        boolean[] longData = new boolean[count];
        for (int i = 0; i < count; i++) {
            Object value = host.deref(stmt.params[i]);
            int type = stmt.types[i];
            types[i] = type;
            if (host.isNull(value) && type != MysqlWire.TYPE_LONG_BLOB) {
                continue;
            }
            switch (type) {
                case MysqlWire.TYPE_LONGLONG -> {
                    if (value instanceof Long) {
                        values[i] = value;
                    } else {
                        double d = host.toDouble(value);
                        if (d >= (double) Long.MAX_VALUE || d < (double) Long.MIN_VALUE) {
                            values[i] = converted(host, value);
                            types[i] = MysqlWire.TYPE_VAR_STRING;
                        } else {
                            values[i] = host.toLong(value);
                        }
                    }
                }
                case MysqlWire.TYPE_DOUBLE -> values[i] = value instanceof Double ? value : host.toDouble(value);
                case MysqlWire.TYPE_LONG_BLOB -> {
                    if (host.isNull(value)) {
                        continue;
                    }
                    if (stmt.blobUsed[i]) {
                        stmt.blobUsed[i] = false;
                        longData[i] = true;
                    } else {
                        values[i] = new byte[0];
                    }
                }
                default -> values[i] = host.isString(value) ? host.bytes(value).clone() : converted(host, value);
            }
        }
        return MysqlWire.execute(stmt.id, types, values, longData);
    }

    /** A value converted to a string, held meanwhile (__toString may run PHP code). */
    private static byte[] converted(PhpHost host, Object value) {
        Object held = host.retained(value);
        Throwable pending = null;
        byte[] bytes = null;
        try {
            bytes = host.toBytes(value);
        } catch (RuntimeException | Error e) {
            pending = e;
        }
        PhpHost.propagate(host.released(held, pending));
        return bytes;
    }

    // ------------------------------------------------------------------ results

    /** The default result handler (use_result): the pending rows, read as they are fetched. */
    private static void use(Stmt stmt) {
        MysqlWire.ResultSet set = stmt.pending;
        stmt.pending = null;
        if (set == null) {
            return;
        }
        stmt.errors.clear();
        stmt.link.errors.clear();
        MysqlResult.Result result = new MysqlResult.Result(stmt.link, set.fields(), set.rows(), true, true,
                set.end());
        result.statement = stmt.errors;
        stmt.result = result;
        stmt.link.owner = result;
        stmt.state = USE_OR_STORE_CALLED;
    }

    /** Whether the statement waits for use or store with the connection still fetching its result. */
    private static boolean waiting(Stmt stmt) {
        return stmt.state == WAITING_USE_OR_STORE && stmt.link.connection == MysqlCore.FETCHING_DATA
                && stmt.link.owner == stmt;
    }

    /** mysqli_stmt_store_result(): the result read whole into the statement (true without one). */
    public static boolean storeResult(PhpHost host, Object object, Stmt stmt, String function) {
        check(host, object, stmt, MysqlCore.VALID);
        try {
            if (stmt.fieldCount == 0) {
                return true;
            }
            if (!waiting(stmt)) {
                stmt.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
                report(host, stmt, function);
                return false;
            }
            clearErrors(stmt);
            MysqlWire.ResultSet set = stmt.pending;
            stmt.pending = null;
            if (!stored(stmt, set)) {
                report(host, stmt, function);
                return false;
            }
            stmt.result = new MysqlResult.Result(stmt.link, set.fields(), set.rows(), true, false, null);
            stmt.affectedRows = set.rows().length;
            stmt.state = USE_OR_STORE_CALLED;
            return true;
        } finally {
            done(host, stmt);
        }
    }

    /** store_result_fetch_data's end: the connection's status (or the error, then on the statement too). */
    private static boolean stored(Stmt stmt, MysqlWire.ResultSet set) {
        MysqlCore.Link link = stmt.link;
        if (set.end() instanceof MysqlWire.Err err) {
            MysqlCore.failed(link, err);
            link.affectedRows = set.rows().length;
            stmt.errors.set(err);
            stmt.result = null;
            stmt.state = PREPARED;
            return false;
        }
        link.insertId = 0;
        MysqlCore.ended(link, (MysqlWire.Ok) set.end());
        link.affectedRows = set.rows().length;
        return true;
    }

    /** mysqli_stmt_get_result(): the result as a buffered mysqli_result; the statement is PREPARED again. */
    public static Object getResult(PhpHost host, Object object, Stmt stmt, String function) {
        check(host, object, stmt, MysqlCore.VALID);
        try {
            if (stmt.fieldCount == 0 || !waiting(stmt)) {
                if (stmt.fieldCount != 0) {
                    stmt.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
                }
                report(host, stmt, function);
                return Boolean.FALSE;
            }
            clearErrors(stmt);
            MysqlWire.ResultSet set = stmt.pending;
            stmt.pending = null;
            if (!stored(stmt, set)) {
                stmt.state = PREPARED;
                report(host, stmt, function);
                return Boolean.FALSE;
            }
            stmt.affectedRows = set.rows().length;
            stmt.state = PREPARED;
            return MysqlResult.object(host, new MysqlResult.Result(stmt.link, set.fields(), set.rows(), true, false,
                    null));
        } finally {
            done(host, stmt);
        }
    }

    /** mysqli_stmt_result_metadata(): the result's fields as a mysqli_result without rows. */
    public static Object resultMetadata(PhpHost host, Object object, Stmt stmt, String function) {
        check(host, object, stmt, MysqlCore.VALID);
        if (stmt.fieldCount == 0 || !stmt.metadata) {
            report(host, stmt, function);
            return Boolean.FALSE;
        }
        return MysqlResult.object(host, new MysqlResult.Result(stmt.link, stmt.fields, new byte[0][], true, false,
                null));
    }

    /**
     * mysqli_stmt_fetch(): the next row into the bound variables; true, null past the end, false on an error
     * (reported).
     */
    public static Object fetch(PhpHost host, Object object, Stmt stmt, String function) {
        check(host, object, stmt, MysqlCore.VALID);
        try {
            if ((stmt.result == null && stmt.pending == null) || stmt.state < WAITING_USE_OR_STORE) {
                stmt.errors.set(MysqlCore.CR_OUT_OF_SYNC, MysqlCore.UNKNOWN_SQLSTATE, MysqlCore.OUT_OF_SYNC);
                report(host, stmt, function);
                return Boolean.FALSE;
            }
            if (stmt.state == WAITING_USE_OR_STORE) {
                use(stmt);
            }
            stmt.state = USER_FETCHING;
            clearErrors(stmt);
            Object[] row = stmt.result.next();
            if (row == null) {
                if (stmt.result.failed) {
                    report(host, stmt, function);
                    return Boolean.FALSE;
                }
                return host.nil();
            }
            assign(host, stmt, row);
            return Boolean.TRUE;
        } finally {
            done(host, stmt);
        }
    }

    /**
     * ZEND_TRY_ASSIGN_VALUE_EX of each column into its bound variable. An old value's destructor may rebind or free
     * the result (php-src goes on into freed memory): the variables are held while the row is assigned, which stops
     * once the binding is no longer this one; a destructor's throw goes on after the rest are assigned.
     */
    private static void assign(PhpHost host, Stmt stmt, Object[] row) {
        Object[] results = stmt.results;
        if (results == null) {
            return;
        }
        for (Object variable : results) {
            host.hold(variable);
        }
        Throwable pending = null;
        for (int i = 0; i < row.length && i < results.length && stmt.results == results; i++) {
            Object value;
            try {
                value = MysqlResult.value(host, row[i]);
            } catch (RuntimeException | Error e) {
                pending = host.chained(e, pending);
                break;
            }
            pending = host.assigned(results[i], value, pending);
        }
        for (Object variable : results) {
            pending = host.unheld(variable, pending);
        }
        PhpHost.propagate(pending);
    }

    /** mysqli_stmt_free_result(): the result given up; the statement is PREPARED again. */
    public static void freeResult(PhpHost host, Object object, Stmt stmt) {
        check(host, object, stmt, MysqlCore.VALID);
        if (stmt.fieldCount == 0) {
            return; // no result set (stmt->result is NULL): nothing changes
        }
        Throwable pending = null;
        try {
            if (stmt.state == WAITING_USE_OR_STORE) {
                use(stmt);
            }
            if (stmt.state > WAITING_USE_OR_STORE) {
                if (stmt.result != null) {
                    stmt.result.skip();
                    stmt.result = null;
                }
                stmt.metadata = false;
                // mysqlnd_stmt_separate_result_bind: the bound variables are let go (a later fetch fills none);
                // a destructor's throw is raised once the statement is PREPARED again
                pending = releasedResults(stmt);
            }
            if (stmt.state > PREPARED) {
                stmt.state = PREPARED;
            }
        } finally {
            done(host, stmt);
        }
        PhpHost.propagate(pending);
    }

    /** mysqli_stmt_reset(): pending rows read off, COM_STMT_RESET when the connection is ready. */
    public static boolean reset(PhpHost host, Object object, Stmt stmt) {
        check(host, object, stmt, MysqlCore.VALID);
        try {
            clearErrors(stmt);
            if (stmt.id == 0) {
                return true;
            }
            if (stmt.blobUsed != null) {
                java.util.Arrays.fill(stmt.blobUsed, false);
            }
            flush(stmt);
            MysqlCore.Link link = stmt.link;
            boolean ok = true;
            if (link.connection == MysqlCore.READY && link.transport != null) {
                List<byte[][]> replies = MysqlCore.send(link, MysqlWire.statement(MysqlWire.COM_STMT_RESET, stmt.id),
                        MysqlWire.Reply.SINGLE);
                if (replies == null) {
                    copyError(stmt);
                    ok = false;
                } else if (MysqlWire.single(replies.get(0)[0], link.eofDeprecated()) instanceof MysqlWire.Err err) {
                    link.errors.set(err);
                    copyError(stmt);
                    ok = false;
                }
            }
            stmt.affectedRows = link.affectedRows;
            stmt.insertId = link.insertId;
            stmt.warnings = link.warnings;
            stmt.serverStatus = link.serverStatus;
            return ok;
        } finally {
            done(host, stmt);
        }
    }

    /** mysqli_stmt_data_seek(): moves a stored result's cursor (an unbuffered one doesn't move). */
    public static void dataSeek(PhpHost host, Object object, Stmt stmt, long offset, String function) {
        if (offset < 0) {
            throw CoreArgs.valueError(host, function, 2, "offset", "must be greater than or equal to 0");
        }
        check(host, object, stmt, MysqlCore.VALID);
        MysqlResult.Result result = stmt.result;
        if (result != null && !result.unbuffered && offset < result.rows.length) {
            result.position = (int) offset;
        }
    }

    /** mysqli_stmt_close(): the statement is closed (and the object can't be used any more). */
    public static boolean close(PhpHost host, Object object, Stmt stmt) {
        check(host, object, stmt, MysqlCore.VALID);
        stmt.status = 0;
        try {
            closeStatement(stmt);
        } finally {
            // the connection's error (cleared by the close) is refreshed whatever a binding's destructor threw
            MysqlCore.refresh(host, stmt.link);
        }
        return true;
    }

    // ------------------------------------------------------------------ what the statement reports

    /** mysqli_stmt_num_rows: the rows stored or fetched so far. */
    static long numRows(Stmt stmt) {
        return stmt.result == null ? 0 : stmt.result.numRows();
    }

    /** What mysqli_stmt_errno(), mysqli_stmt_affected_rows(), ... read from a statement. */
    public enum Info {
        ERRNO, ERROR, ERROR_LIST, SQLSTATE, AFFECTED_ROWS, INSERT_ID, NUM_ROWS, PARAM_COUNT, FIELD_COUNT
    }

    /** One of the statement's values (errno, error and error_list allowed for an initialized statement). */
    public static Object info(PhpHost host, Object object, Stmt stmt, Info what) {
        check(host, object, stmt, what == Info.ERRNO || what == Info.ERROR || what == Info.ERROR_LIST
                ? MysqlCore.INITIALIZED : MysqlCore.VALID);
        return switch (what) {
            case ERRNO -> (long) stmt.errors.errno;
            case ERROR -> host.string(MysqlCore.bytes(stmt.errors.message));
            case ERROR_LIST -> stmt.errors.toArray(host);
            case SQLSTATE -> host.string(MysqlCore.bytes(stmt.errors.sqlState()));
            case AFFECTED_ROWS -> MysqlCore.unsigned(host, stmt.affectedRows);
            case INSERT_ID -> MysqlCore.unsigned(host, stmt.insertId);
            case NUM_ROWS -> MysqlCore.unsigned(host, numRows(stmt));
            case PARAM_COUNT -> (long) stmt.paramCount;
            case FIELD_COUNT -> (long) stmt.fieldCount;
        };
    }
}
