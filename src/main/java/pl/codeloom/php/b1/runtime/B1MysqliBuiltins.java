package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.Ascii;
import pl.codeloom.php.core.MysqlCore;
import pl.codeloom.php.core.MysqlResult;
import pl.codeloom.php.core.MysqlStatement;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ext/mysqli on B1: zend_parse_parameters here, the shared core's {@link MysqlCore}, {@link MysqlResult} and
 * {@link MysqlStatement} (Truffle PHP's too) for the rest. The mysqli, mysqli_result and mysqli_stmt objects are
 * internal objects carrying the core's state, their properties written by the core after each operation; the
 * object-oriented API (new mysqli, $mysqli->query()) is declined. Arguments are held for the call: a diagnostic's
 * error handler may drop the variables they came from.
 */
final class B1MysqliBuiltins extends B1Module {
    private static final int INIT = 0, REAL_CONNECT = 1, CONNECT = 2, CLOSE = 3, CONNECT_ERRNO = 4,
            CONNECT_ERROR = 5, QUERY = 6, REAL_QUERY = 7, MULTI_QUERY = 8, STORE_RESULT = 9, USE_RESULT = 10,
            MORE_RESULTS = 11, NEXT_RESULT = 12, ESCAPE = 13, SET_CHARSET = 14, CHARACTER_SET_NAME = 15,
            SELECT_DB = 16, PING = 17, INFO = 18, CLIENT_INFO = 19, CLIENT_VERSION = 20, REPORT = 21, OPTIONS = 22,
            BEGIN = 23, COMMIT = 24, ROLLBACK = 25, AUTOCOMMIT = 26, SAVEPOINT = 27, RELEASE_SAVEPOINT = 28;
    private static final int FETCH_ASSOC = 40, FETCH_ROW = 41, FETCH_ARRAY = 42, FETCH_OBJECT = 43, FETCH_ALL = 44,
            FETCH_COLUMN = 45, NUM_ROWS = 46, NUM_FIELDS = 47, FREE_RESULT = 48, DATA_SEEK = 49, FETCH_FIELD = 50,
            FETCH_FIELDS = 51, FETCH_FIELD_DIRECT = 52, FIELD_SEEK = 53, FIELD_TELL = 54, FETCH_LENGTHS = 55;
    private static final int PREPARE = 60, STMT_INIT = 61, STMT_PREPARE = 62, BIND_PARAM = 63, EXECUTE = 64,
            BIND_RESULT = 65, FETCH = 66, GET_RESULT = 67, STMT_STORE_RESULT = 68, STMT_FREE_RESULT = 69,
            STMT_CLOSE = 70, STMT_RESET = 71, STMT_DATA_SEEK = 72, RESULT_METADATA = 73, SEND_LONG_DATA = 74,
            STMT_INFO = 75;
    /** The mysqli_errno()-like readers: ids from LINK_INFO + MysqlCore.Info ordinal, STMT_INFO's likewise. */
    private static final int LINK_INFO = 100, STMT_INFO_BASE = 200;

    static void register(B1BuiltinRegistry.Builder b) {
        B1MysqliBuiltins m = new B1MysqliBuiltins();
        registerLink(b, m);
        registerResult(b, m);
        registerStatement(b, m);
        b.addClass("mysqli", () -> internal("mysqli", List.of("affected_rows", "client_info", "client_version",
                "connect_errno", "connect_error", "errno", "error", "error_list", "field_count", "host_info", "info",
                "insert_id", "server_info", "server_version", "sqlstate", "protocol_version", "thread_id",
                "warning_count"), Set.of(), LINK_METHODS));
        b.addClass("mysqli_result", () -> internal("mysqli_result", List.of("current_field", "field_count",
                "lengths", "num_rows", "type"), Set.of("iteratoraggregate", "traversable"), RESULT_METHODS));
        b.addClass("mysqli_stmt", () -> internal("mysqli_stmt", List.of("affected_rows", "insert_id", "num_rows",
                "param_count", "field_count", "errno", "error", "error_list", "sqlstate", "id"), Set.of(),
                STMT_METHODS));
    }

    private static void registerLink(B1BuiltinRegistry.Builder b, B1MysqliBuiltins m) {
        b.add("mysqli_init", m, INIT);
        b.add("mysqli_real_connect", m, REAL_CONNECT);
        b.add("mysqli_connect", m, CONNECT);
        b.add("mysqli_close", m, CLOSE);
        b.add("mysqli_connect_errno", m, CONNECT_ERRNO);
        b.add("mysqli_connect_error", m, CONNECT_ERROR);
        b.add("mysqli_query", m, QUERY);
        b.add("mysqli_real_query", m, REAL_QUERY);
        b.add("mysqli_multi_query", m, MULTI_QUERY);
        b.add("mysqli_store_result", m, STORE_RESULT);
        b.add("mysqli_use_result", m, USE_RESULT);
        b.add("mysqli_more_results", m, MORE_RESULTS);
        b.add("mysqli_next_result", m, NEXT_RESULT);
        b.add("mysqli_real_escape_string", m, ESCAPE);
        b.add("mysqli_escape_string", m, ESCAPE);
        b.add("mysqli_set_charset", m, SET_CHARSET);
        b.add("mysqli_character_set_name", m, CHARACTER_SET_NAME);
        b.add("mysqli_select_db", m, SELECT_DB);
        b.add("mysqli_ping", m, PING);
        b.add("mysqli_get_client_info", m, CLIENT_INFO);
        b.add("mysqli_get_client_version", m, CLIENT_VERSION);
        b.add("mysqli_report", m, REPORT);
        b.add("mysqli_options", m, OPTIONS);
        b.add("mysqli_set_opt", m, OPTIONS);
        b.add("mysqli_begin_transaction", m, BEGIN);
        b.add("mysqli_commit", m, COMMIT);
        b.add("mysqli_rollback", m, ROLLBACK);
        b.add("mysqli_autocommit", m, AUTOCOMMIT);
        b.add("mysqli_savepoint", m, SAVEPOINT);
        b.add("mysqli_release_savepoint", m, RELEASE_SAVEPOINT);
        String[] readers = {"mysqli_errno", "mysqli_error", "mysqli_sqlstate", "mysqli_error_list",
            "mysqli_affected_rows", "mysqli_insert_id", "mysqli_field_count", "mysqli_info", "mysqli_warning_count",
            "mysqli_get_server_info", "mysqli_get_server_version", "mysqli_get_host_info", "mysqli_get_proto_info",
            "mysqli_thread_id"};
        for (MysqlCore.Info info : MysqlCore.Info.values()) {
            b.add(readers[info.ordinal()], m, LINK_INFO + info.ordinal());
        }
    }

    private static void registerResult(B1BuiltinRegistry.Builder b, B1MysqliBuiltins m) {
        b.add("mysqli_fetch_assoc", m, FETCH_ASSOC);
        b.add("mysqli_fetch_row", m, FETCH_ROW);
        b.add("mysqli_fetch_array", m, FETCH_ARRAY);
        b.add("mysqli_fetch_object", m, FETCH_OBJECT);
        b.add("mysqli_fetch_all", m, FETCH_ALL);
        b.add("mysqli_fetch_column", m, FETCH_COLUMN);
        b.add("mysqli_num_rows", m, NUM_ROWS);
        b.add("mysqli_num_fields", m, NUM_FIELDS);
        b.add("mysqli_free_result", m, FREE_RESULT);
        b.add("mysqli_data_seek", m, DATA_SEEK);
        b.add("mysqli_fetch_field", m, FETCH_FIELD);
        b.add("mysqli_fetch_fields", m, FETCH_FIELDS);
        b.add("mysqli_fetch_field_direct", m, FETCH_FIELD_DIRECT);
        b.add("mysqli_field_seek", m, FIELD_SEEK);
        b.add("mysqli_field_tell", m, FIELD_TELL);
        b.add("mysqli_fetch_lengths", m, FETCH_LENGTHS);
    }

    private static void registerStatement(B1BuiltinRegistry.Builder b, B1MysqliBuiltins m) {
        b.add("mysqli_prepare", m, PREPARE);
        b.add("mysqli_stmt_init", m, STMT_INIT);
        b.add("mysqli_stmt_prepare", m, STMT_PREPARE);
        b.add("mysqli_stmt_bind_param", m, BIND_PARAM);
        b.add("mysqli_stmt_execute", m, EXECUTE);
        b.add("mysqli_execute", m, EXECUTE);
        b.add("mysqli_stmt_bind_result", m, BIND_RESULT);
        b.add("mysqli_stmt_fetch", m, FETCH);
        b.add("mysqli_stmt_get_result", m, GET_RESULT);
        b.add("mysqli_stmt_store_result", m, STMT_STORE_RESULT);
        b.add("mysqli_stmt_free_result", m, STMT_FREE_RESULT);
        b.add("mysqli_stmt_close", m, STMT_CLOSE);
        b.add("mysqli_stmt_reset", m, STMT_RESET);
        b.add("mysqli_stmt_data_seek", m, STMT_DATA_SEEK);
        b.add("mysqli_stmt_result_metadata", m, RESULT_METADATA);
        b.add("mysqli_stmt_send_long_data", m, SEND_LONG_DATA);
        String[] readers = {"mysqli_stmt_errno", "mysqli_stmt_error", "mysqli_stmt_error_list",
            "mysqli_stmt_sqlstate", "mysqli_stmt_affected_rows", "mysqli_stmt_insert_id", "mysqli_stmt_num_rows",
            "mysqli_stmt_param_count", "mysqli_stmt_field_count"};
        for (MysqlStatement.Info info : MysqlStatement.Info.values()) {
            b.add(readers[info.ordinal()], m, STMT_INFO_BASE + info.ordinal());
        }
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object[] held = hold(args.clone());
        Object result = null;
        Throwable pending = null;
        try {
            result = fn.id >= STMT_INFO_BASE ? statementInfo(ctx, fn, args)
                    : fn.id >= LINK_INFO ? linkInfo(ctx, fn, args)
                    : fn.id >= PREPARE ? statement(ctx, fn, args)
                    : fn.id >= FETCH_ASSOC ? result(ctx, fn, args)
                    : fn.id >= QUERY ? session(ctx, fn, args) : connection(ctx, fn, args);
        } catch (Throwable ex) {
            pending = ex;
        }
        pending = release(ctx, held, pending);
        if (pending != null) B1Thrown.propagate(B1Thrown.released(ctx, result, pending));
        return result;
    }

    // ------------------------------------------------------------------ links

    private static MysqlCore.Link link(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return MysqlCore.link(host(ctx), arg(args, 0), fn.name, 1, fn.paramName(0));
    }

    private Object connection(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case INIT: return MysqlCore.init(host(ctx));
            case REAL_CONNECT: {
                MysqlCore.Link link = link(ctx, fn, args);
                byte[] hostname = nullableStr(ctx, fn, args, 1);
                byte[] user = nullableStr(ctx, fn, args, 2);
                byte[] password = nullableStr(ctx, fn, args, 3);
                byte[] database = nullableStr(ctx, fn, args, 4);
                Long port = nullableLng(ctx, fn, args, 5);
                byte[] socket = nullableStr(ctx, fn, args, 6);
                long flags = lng(ctx, fn, args, 7, 0);
                if ((flags & MysqlCore.CLIENT_SSL) != 0) throw ctx.unsupported("mysqli_real_connect() with MYSQLI_CLIENT_SSL");
                return MysqlCore.realConnect(host(ctx), args[0], link, hostname, user, password, database, port, socket,
                        flags, fn.name);
            }
            case CONNECT: {
                byte[] hostname = nullableStr(ctx, fn, args, 0);
                byte[] user = nullableStr(ctx, fn, args, 1);
                byte[] password = nullableStr(ctx, fn, args, 2);
                byte[] database = nullableStr(ctx, fn, args, 3);
                Long port = nullableLng(ctx, fn, args, 4);
                byte[] socket = nullableStr(ctx, fn, args, 5);
                return MysqlCore.connect(host(ctx), hostname, user, password, database, port, socket, fn.name);
            }
            case CLOSE: return MysqlCore.close(host(ctx), args[0], link(ctx, fn, args));
            case CONNECT_ERRNO: return MysqlCore.connectErrno(host(ctx));
            case CONNECT_ERROR: return MysqlCore.connectError(host(ctx));
            default: throw new IllegalStateException(fn.name);
        }
    }

    private Object session(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (fn.id == CLIENT_INFO) {
            if (has(args, 0)) {
                if (args[0] != null) link(ctx, fn, args);
                host(ctx).deprecated(fn.name + "(): Passing connection object as an argument is deprecated");
            }
            return MysqlCore.clientInfo(host(ctx));
        }
        if (fn.id == CLIENT_VERSION) return MysqlCore.clientVersion();
        if (fn.id == REPORT) return MysqlCore.report(host(ctx), lng(ctx, fn, args[0], 0));
        if (fn.id == PING) {
            host(ctx).deprecated("Function mysqli_ping() is deprecated since 8.4, because the reconnect feature has "
                    + "been removed in PHP 8.2 and this function is now redundant");
        }
        MysqlCore.Link link = link(ctx, fn, args);
        Object object = args[0];
        switch (fn.id) {
            case QUERY: {
                byte[] sql = str(ctx, fn, args[1], 1);
                long mode = lng(ctx, fn, args, 2, MysqlCore.STORE_RESULT);
                if ((mode & MysqlCore.ASYNC) != 0 && mode == (int) mode
                        && ((mode & ~MysqlCore.ASYNC) == MysqlCore.USE_RESULT
                        || (mode & ~(MysqlCore.ASYNC | MysqlCore.STORE_RESULT_COPY_DATA)) == MysqlCore.STORE_RESULT))
                    throw ctx.unsupported("mysqli_query() with MYSQLI_ASYNC");
                return MysqlCore.query(host(ctx), object, link, sql, mode, fn.name);
            }
            case REAL_QUERY: return MysqlCore.realQuery(host(ctx), object, link, str(ctx, fn, args[1], 1), fn.name);
            case MULTI_QUERY: return MysqlCore.multiQuery(host(ctx), object, link, str(ctx, fn, args[1], 1), fn.name);
            case STORE_RESULT: {
                if (has(args, 1)) {
                    lng(ctx, fn, args[1], 1);
                    host(ctx).deprecated("Passing the $mode parameter is deprecated since 8.4, as it has been ignored since 8.1");
                }
                return MysqlCore.storeResult(host(ctx), object, link, fn.name);
            }
            case USE_RESULT: return MysqlCore.useResult(host(ctx), object, link, fn.name);
            case MORE_RESULTS: return MysqlCore.moreResults(host(ctx), object, link);
            case NEXT_RESULT: return MysqlCore.nextResult(host(ctx), object, link, fn.name);
            case ESCAPE: return MysqlCore.escape(host(ctx), object, link, str(ctx, fn, args[1], 1));
            case SET_CHARSET: return MysqlCore.setCharset(host(ctx), object, link, str(ctx, fn, args[1], 1), fn.name);
            case CHARACTER_SET_NAME: return MysqlCore.characterSetName(host(ctx), object, link);
            case SELECT_DB: return MysqlCore.selectDb(host(ctx), object, link, str(ctx, fn, args[1], 1), fn.name);
            case PING: return MysqlCore.ping(host(ctx), object, link, fn.name);
            case OPTIONS: return MysqlCore.options(host(ctx), object, link, lng(ctx, fn, args[1], 1), args[2]);
            case BEGIN: case COMMIT: case ROLLBACK: {
                long flags = lng(ctx, fn, args, 1, 0);
                byte[] name = nullableStr(ctx, fn, args, 2);
                if (fn.id == BEGIN) return MysqlCore.beginTransaction(host(ctx), object, link, flags, name, fn.name);
                return MysqlCore.endTransaction(host(ctx), object, link, fn.id == COMMIT, flags, name, fn.name);
            }
            case AUTOCOMMIT: return MysqlCore.autocommit(host(ctx), object, link, bool(ctx, fn, args[1], 1), fn.name);
            case SAVEPOINT: case RELEASE_SAVEPOINT:
                return MysqlCore.savepoint(host(ctx), object, link, str(ctx, fn, args[1], 1), fn.id == RELEASE_SAVEPOINT,
                        fn.name);
            default: throw new IllegalStateException(fn.name);
        }
    }

    private Object linkInfo(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        MysqlCore.Link link = link(ctx, fn, args);
        return MysqlCore.info(host(ctx), args[0], link, MysqlCore.Info.values()[fn.id - LINK_INFO]);
    }

    // ------------------------------------------------------------------ results

    private Object result(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        MysqlResult.Result result = MysqlResult.result(host(ctx), arg(args, 0), fn.name, 1);
        Object object = args[0];
        switch (fn.id) {
            case FETCH_ASSOC: return MysqlResult.fetchArray(host(ctx), object, result, MysqlResult.ASSOC, fn.name);
            case FETCH_ROW: return MysqlResult.fetchArray(host(ctx), object, result, MysqlResult.NUM, fn.name);
            case FETCH_ARRAY:
                return MysqlResult.fetchArray(host(ctx), object, result, lng(ctx, fn, args, 1, MysqlResult.BOTH), fn.name);
            case FETCH_OBJECT: return fetchObject(ctx, fn, args, result);
            case FETCH_ALL:
                return MysqlResult.fetchAll(host(ctx), object, result, lng(ctx, fn, args, 1, MysqlResult.NUM), fn.name);
            case FETCH_COLUMN:
                return MysqlResult.fetchColumn(host(ctx), object, result, lng(ctx, fn, args, 1, 0), fn.name);
            case NUM_ROWS: return MysqlResult.numRows(host(ctx), object, result, fn.name);
            case NUM_FIELDS: return MysqlResult.numFields(host(ctx), object, result);
            case FREE_RESULT: MysqlResult.free(host(ctx), object, result); return null;
            case DATA_SEEK: return MysqlResult.dataSeek(host(ctx), object, result, lng(ctx, fn, args[1], 1), fn.name);
            case FETCH_FIELD: return MysqlResult.fetchField(host(ctx), object, result);
            case FETCH_FIELDS: return MysqlResult.fetchFields(host(ctx), object, result);
            case FETCH_FIELD_DIRECT:
                return MysqlResult.fetchFieldDirect(host(ctx), object, result, lng(ctx, fn, args[1], 1), fn.name);
            case FIELD_SEEK: return MysqlResult.fieldSeek(host(ctx), object, result, lng(ctx, fn, args[1], 1), fn.name);
            case FIELD_TELL: return MysqlResult.fieldTell(host(ctx), object, result);
            case FETCH_LENGTHS: return MysqlResult.fetchLengths(host(ctx), object, result);
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** mysqli_fetch_object(): into a stdClass; another class (its constructor, its declared properties) is declined. */
    private static Object fetchObject(B1RequestContext ctx, B1Builtin fn, Object[] args, MysqlResult.Result result) {
        if (has(args, 1)) {
            byte[] name = str(ctx, fn, args[1], 1);
            if (!Ascii.lower(new String(name, StandardCharsets.ISO_8859_1)).equals("stdclass"))
                throw ctx.unsupported("mysqli_fetch_object() into a class other than stdClass");
        }
        int constructorArguments = has(args, 2) ? arr(ctx, fn, args[2], 2).size() : 0;
        return MysqlResult.fetchObject(host(ctx), args[0], result, constructorArguments, fn.name);
    }

    // ------------------------------------------------------------------ statements

    private Object statement(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (fn.id == PREPARE || fn.id == STMT_INIT) {
            MysqlCore.Link link = link(ctx, fn, args);
            if (fn.id == STMT_INIT) return MysqlStatement.init(host(ctx), args[0], link);
            return MysqlStatement.prepare(host(ctx), args[0], link, str(ctx, fn, args[1], 1), fn.name);
        }
        if (fn.name.equals("mysqli_execute")) {
            host(ctx).deprecated("Function mysqli_execute() is deprecated since 8.5, use mysqli_stmt_execute() instead");
        }
        MysqlStatement.Stmt stmt = MysqlStatement.stmt(host(ctx), arg(args, 0), fn.name, 1);
        Object object = args[0];
        switch (fn.id) {
            case STMT_PREPARE: return MysqlStatement.prepare(host(ctx), object, stmt, str(ctx, fn, args[1], 1), fn.name);
            case BIND_PARAM: {
                byte[] types = str(ctx, fn, args[1], 1);
                Object[] vars = Arrays.copyOfRange(args, 2, args.length);
                return MysqlStatement.bindParam(host(ctx), object, stmt, types, vars, fn.name);
            }
            case EXECUTE: {
                Object params = has(args, 1) && args[1] != null ? arr(ctx, fn, args[1], 1) : null;
                return MysqlStatement.execute(host(ctx), object, stmt, params, fn.name);
            }
            case BIND_RESULT:
                return MysqlStatement.bindResult(host(ctx), object, stmt, Arrays.copyOfRange(args, 1, args.length));
            case FETCH: return MysqlStatement.fetch(host(ctx), object, stmt, fn.name);
            case GET_RESULT: return MysqlStatement.getResult(host(ctx), object, stmt, fn.name);
            case STMT_STORE_RESULT: return MysqlStatement.storeResult(host(ctx), object, stmt, fn.name);
            case STMT_FREE_RESULT: MysqlStatement.freeResult(host(ctx), object, stmt); return null;
            case STMT_CLOSE: return MysqlStatement.close(host(ctx), object, stmt);
            case STMT_RESET: return MysqlStatement.reset(host(ctx), object, stmt);
            case STMT_DATA_SEEK:
                MysqlStatement.dataSeek(host(ctx), object, stmt, lng(ctx, fn, args[1], 1), fn.name);
                return null;
            case RESULT_METADATA: return MysqlStatement.resultMetadata(host(ctx), object, stmt, fn.name);
            case SEND_LONG_DATA: {
                long param = lng(ctx, fn, args[1], 1);
                byte[] data = str(ctx, fn, args[2], 2);
                return MysqlStatement.sendLongData(host(ctx), object, stmt, param, data, fn.name);
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    private Object statementInfo(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        MysqlStatement.Stmt stmt = MysqlStatement.stmt(host(ctx), arg(args, 0), fn.name, 1);
        return MysqlStatement.info(host(ctx), args[0], stmt, MysqlStatement.Info.values()[fn.id - STMT_INFO_BASE]);
    }

    // ------------------------------------------------------------------ classes

    /** The object-oriented API's methods, declined (B1 models the procedural API). */
    private static final List<String> LINK_METHODS = List.of("autocommit", "begin_transaction", "change_user",
            "character_set_name", "close", "commit", "connect", "dump_debug_info", "debug", "get_charset",
            "execute_query", "get_client_info", "get_connection_stats", "get_server_info", "get_warnings", "init",
            "kill", "multi_query", "more_results", "next_result", "ping", "poll", "prepare", "query", "real_connect",
            "real_escape_string", "reap_async_query", "escape_string", "real_query", "release_savepoint", "rollback",
            "savepoint", "select_db", "set_charset", "options", "set_opt", "ssl_set", "stat", "stmt_init",
            "store_result", "thread_safe", "use_result", "refresh");
    private static final List<String> RESULT_METHODS = List.of("close", "free", "data_seek", "fetch_field",
            "fetch_fields", "fetch_field_direct", "fetch_all", "fetch_array", "fetch_assoc", "fetch_object",
            "fetch_row", "fetch_column", "field_seek", "free_result", "getIterator");
    private static final List<String> STMT_METHODS = List.of("attr_get", "attr_set", "bind_param", "bind_result",
            "close", "data_seek", "execute", "fetch", "get_warnings", "result_metadata", "more_results", "next_result",
            "num_rows", "send_long_data", "free_result", "reset", "prepare", "store_result", "get_result");

    /** A mysqli class: its properties as PHP's read handlers list them, every method (and new) declined. */
    private static B1RequestContext.ClassDef internal(String name, List<String> props, Set<String> interfaces,
                                                      List<String> methods) {
        Map<String, B1Callable> table = new HashMap<>();
        table.put("__construct", new Declined(name + "::__construct"));
        for (String method : methods) table.put(Ascii.lower(method), new Declined(name + "::" + method));
        return new B1RequestContext.ClassDef(name, props, table, Map.of(), Map.of(), null, interfaces, false);
    }

    /** A method of the object-oriented mysqli API: B1 stops rather than run it. */
    private static final class Declined extends B1Callable {
        Declined(String display) {
            super(new boolean[0], new String[0]);
            this.display = display;
        }
        private UnsupportedOperationException decline(B1RequestContext ctx) {
            return ctx.unsupported(display + "() (the object-oriented mysqli API)");
        }
        @Override public Object invoke0(B1RequestContext ctx, B1Object self) { throw decline(ctx); }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { throw decline(ctx); }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { throw decline(ctx); }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { throw decline(ctx); }
    }

    /**
     * mysqli_sql_exception (a RuntimeException): the built-in exception methods, getSqlState(), and its protected
     * $sqlstate ("00000" until set; B1 declares the built-in exceptions' properties public).
     */
    static B1RequestContext.ClassDef exceptionClass(Map<String, B1Callable> exceptionMethods) {
        Map<String, B1Callable> methods = new HashMap<>(exceptionMethods);
        methods.put("getsqlstate", new SqlState());
        Map<String, B1RequestContext.Property> properties = Map.of("sqlstate",
                new B1RequestContext.Property(null, false, true, B1Bytes.ofUtf8("00000")));
        return new B1RequestContext.ClassDef("mysqli_sql_exception", List.of("message", "file", "line", "code", "trace",
                "previous", "sqlstate"), methods, Map.of(), properties, null);
    }

    /** mysqli_sql_exception::getSqlState(): zval_get_string of $sqlstate. */
    private static final class SqlState extends B1Callable {
        SqlState() {
            super(new boolean[0], new String[0]);
            display = "mysqli_sql_exception::getSqlState";
        }
        private static B1Thrown count(B1RequestContext ctx, int given) {
            return ctx.error("ArgumentCountError", "mysqli_sql_exception::getSqlState() expects exactly 0 arguments, "
                    + given + " given");
        }
        @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
            return B1Bytes.wrap(ctx.stringBytes(self.read("sqlstate")));
        }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) { throw count(ctx, 1); }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) { throw count(ctx, 2); }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) { throw count(ctx, args.length); }
    }
}
