package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.Ascii;
import pl.codeloom.php.core.CoreArgs;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** PHP 8.5 PDO class tables, argument names, reference positions and constants. */
final class B1PdoClasses {
    private B1PdoClasses() {}

    static final int PARAM_NULL = 0;
    static final int PARAM_BOOL = 5;
    static final int PARAM_INT = 1;
    static final int PARAM_STR = 2;
    static final int PARAM_LOB = 3;
    static final int PARAM_STMT = 4;
    static final long PARAM_INPUT_OUTPUT = 2147483648L;
    static final int PARAM_STR_NATL = 1073741824;
    static final int PARAM_STR_CHAR = 536870912;
    static final int PARAM_EVT_ALLOC = 0;
    static final int PARAM_EVT_FREE = 1;
    static final int PARAM_EVT_EXEC_PRE = 2;
    static final int PARAM_EVT_EXEC_POST = 3;
    static final int PARAM_EVT_FETCH_PRE = 4;
    static final int PARAM_EVT_FETCH_POST = 5;
    static final int PARAM_EVT_NORMALIZE = 6;
    static final int FETCH_DEFAULT = 0;
    static final int FETCH_LAZY = 1;
    static final int FETCH_ASSOC = 2;
    static final int FETCH_NUM = 3;
    static final int FETCH_BOTH = 4;
    static final int FETCH_OBJ = 5;
    static final int FETCH_BOUND = 6;
    static final int FETCH_COLUMN = 7;
    static final int FETCH_CLASS = 8;
    static final int FETCH_INTO = 9;
    static final int FETCH_FUNC = 10;
    static final int FETCH_GROUP = 32;
    static final int FETCH_UNIQUE = 64;
    static final int FETCH_KEY_PAIR = 12;
    static final int FETCH_CLASSTYPE = 128;
    static final int FETCH_SERIALIZE = 512;
    static final int FETCH_PROPS_LATE = 256;
    static final int FETCH_NAMED = 11;
    static final int ATTR_AUTOCOMMIT = 0;
    static final int ATTR_PREFETCH = 1;
    static final int ATTR_TIMEOUT = 2;
    static final int ATTR_ERRMODE = 3;
    static final int ATTR_SERVER_VERSION = 4;
    static final int ATTR_CLIENT_VERSION = 5;
    static final int ATTR_SERVER_INFO = 6;
    static final int ATTR_CONNECTION_STATUS = 7;
    static final int ATTR_CASE = 8;
    static final int ATTR_CURSOR_NAME = 9;
    static final int ATTR_CURSOR = 10;
    static final int ATTR_ORACLE_NULLS = 11;
    static final int ATTR_PERSISTENT = 12;
    static final int ATTR_STATEMENT_CLASS = 13;
    static final int ATTR_FETCH_TABLE_NAMES = 14;
    static final int ATTR_FETCH_CATALOG_NAMES = 15;
    static final int ATTR_DRIVER_NAME = 16;
    static final int ATTR_STRINGIFY_FETCHES = 17;
    static final int ATTR_MAX_COLUMN_LEN = 18;
    static final int ATTR_EMULATE_PREPARES = 20;
    static final int ATTR_DEFAULT_FETCH_MODE = 19;
    static final int ATTR_DEFAULT_STR_PARAM = 21;
    static final int ERRMODE_SILENT = 0;
    static final int ERRMODE_WARNING = 1;
    static final int ERRMODE_EXCEPTION = 2;
    static final int CASE_NATURAL = 0;
    static final int CASE_LOWER = 2;
    static final int CASE_UPPER = 1;
    static final int NULL_NATURAL = 0;
    static final int NULL_EMPTY_STRING = 1;
    static final int NULL_TO_STRING = 2;
    static final String ERR_NONE = "00000";
    static final int FETCH_ORI_NEXT = 0;
    static final int FETCH_ORI_PRIOR = 1;
    static final int FETCH_ORI_FIRST = 2;
    static final int FETCH_ORI_LAST = 3;
    static final int FETCH_ORI_ABS = 4;
    static final int FETCH_ORI_REL = 5;
    static final int CURSOR_FWDONLY = 0;
    static final int CURSOR_SCROLL = 1;
    static final int SQLITE_DETERMINISTIC = 2048;
    static final int SQLITE_ATTR_OPEN_FLAGS = 1000;
    static final int SQLITE_OPEN_READONLY = 1;
    static final int SQLITE_OPEN_READWRITE = 2;
    static final int SQLITE_OPEN_CREATE = 4;
    static final int SQLITE_ATTR_READONLY_STATEMENT = 1001;
    static final int SQLITE_ATTR_EXTENDED_RESULT_CODES = 1002;
    static final int MYSQL_ATTR_USE_BUFFERED_QUERY = 1000;
    static final int MYSQL_ATTR_LOCAL_INFILE = 1001;
    static final int MYSQL_ATTR_INIT_COMMAND = 1002;
    static final int MYSQL_ATTR_COMPRESS = 1003;
    static final int MYSQL_ATTR_DIRECT_QUERY = 20;
    static final int MYSQL_ATTR_FOUND_ROWS = 1004;
    static final int MYSQL_ATTR_IGNORE_SPACE = 1005;
    static final int MYSQL_ATTR_SSL_KEY = 1006;
    static final int MYSQL_ATTR_SSL_CERT = 1007;
    static final int MYSQL_ATTR_SSL_CA = 1008;
    static final int MYSQL_ATTR_SSL_CAPATH = 1009;
    static final int MYSQL_ATTR_SSL_CIPHER = 1010;
    static final int MYSQL_ATTR_SERVER_PUBLIC_KEY = 1011;
    static final int MYSQL_ATTR_MULTI_STATEMENTS = 1012;
    static final int MYSQL_ATTR_SSL_VERIFY_SERVER_CERT = 1013;
    static final int MYSQL_ATTR_LOCAL_INFILE_DIRECTORY = 1014;

    private static Map<String, Object> constants() {
        Map<String, Object> constants = new LinkedHashMap<>();
        constants.put("PARAM_NULL", (long) PARAM_NULL);
        constants.put("PARAM_BOOL", (long) PARAM_BOOL);
        constants.put("PARAM_INT", (long) PARAM_INT);
        constants.put("PARAM_STR", (long) PARAM_STR);
        constants.put("PARAM_LOB", (long) PARAM_LOB);
        constants.put("PARAM_STMT", (long) PARAM_STMT);
        constants.put("PARAM_INPUT_OUTPUT", PARAM_INPUT_OUTPUT);
        constants.put("PARAM_STR_NATL", (long) PARAM_STR_NATL);
        constants.put("PARAM_STR_CHAR", (long) PARAM_STR_CHAR);
        constants.put("PARAM_EVT_ALLOC", (long) PARAM_EVT_ALLOC);
        constants.put("PARAM_EVT_FREE", (long) PARAM_EVT_FREE);
        constants.put("PARAM_EVT_EXEC_PRE", (long) PARAM_EVT_EXEC_PRE);
        constants.put("PARAM_EVT_EXEC_POST", (long) PARAM_EVT_EXEC_POST);
        constants.put("PARAM_EVT_FETCH_PRE", (long) PARAM_EVT_FETCH_PRE);
        constants.put("PARAM_EVT_FETCH_POST", (long) PARAM_EVT_FETCH_POST);
        constants.put("PARAM_EVT_NORMALIZE", (long) PARAM_EVT_NORMALIZE);
        constants.put("FETCH_DEFAULT", (long) FETCH_DEFAULT);
        constants.put("FETCH_LAZY", (long) FETCH_LAZY);
        constants.put("FETCH_ASSOC", (long) FETCH_ASSOC);
        constants.put("FETCH_NUM", (long) FETCH_NUM);
        constants.put("FETCH_BOTH", (long) FETCH_BOTH);
        constants.put("FETCH_OBJ", (long) FETCH_OBJ);
        constants.put("FETCH_BOUND", (long) FETCH_BOUND);
        constants.put("FETCH_COLUMN", (long) FETCH_COLUMN);
        constants.put("FETCH_CLASS", (long) FETCH_CLASS);
        constants.put("FETCH_INTO", (long) FETCH_INTO);
        constants.put("FETCH_FUNC", (long) FETCH_FUNC);
        constants.put("FETCH_GROUP", (long) FETCH_GROUP);
        constants.put("FETCH_UNIQUE", (long) FETCH_UNIQUE);
        constants.put("FETCH_KEY_PAIR", (long) FETCH_KEY_PAIR);
        constants.put("FETCH_CLASSTYPE", (long) FETCH_CLASSTYPE);
        constants.put("FETCH_SERIALIZE", (long) FETCH_SERIALIZE);
        constants.put("FETCH_PROPS_LATE", (long) FETCH_PROPS_LATE);
        constants.put("FETCH_NAMED", (long) FETCH_NAMED);
        constants.put("ATTR_AUTOCOMMIT", (long) ATTR_AUTOCOMMIT);
        constants.put("ATTR_PREFETCH", (long) ATTR_PREFETCH);
        constants.put("ATTR_TIMEOUT", (long) ATTR_TIMEOUT);
        constants.put("ATTR_ERRMODE", (long) ATTR_ERRMODE);
        constants.put("ATTR_SERVER_VERSION", (long) ATTR_SERVER_VERSION);
        constants.put("ATTR_CLIENT_VERSION", (long) ATTR_CLIENT_VERSION);
        constants.put("ATTR_SERVER_INFO", (long) ATTR_SERVER_INFO);
        constants.put("ATTR_CONNECTION_STATUS", (long) ATTR_CONNECTION_STATUS);
        constants.put("ATTR_CASE", (long) ATTR_CASE);
        constants.put("ATTR_CURSOR_NAME", (long) ATTR_CURSOR_NAME);
        constants.put("ATTR_CURSOR", (long) ATTR_CURSOR);
        constants.put("ATTR_ORACLE_NULLS", (long) ATTR_ORACLE_NULLS);
        constants.put("ATTR_PERSISTENT", (long) ATTR_PERSISTENT);
        constants.put("ATTR_STATEMENT_CLASS", (long) ATTR_STATEMENT_CLASS);
        constants.put("ATTR_FETCH_TABLE_NAMES", (long) ATTR_FETCH_TABLE_NAMES);
        constants.put("ATTR_FETCH_CATALOG_NAMES", (long) ATTR_FETCH_CATALOG_NAMES);
        constants.put("ATTR_DRIVER_NAME", (long) ATTR_DRIVER_NAME);
        constants.put("ATTR_STRINGIFY_FETCHES", (long) ATTR_STRINGIFY_FETCHES);
        constants.put("ATTR_MAX_COLUMN_LEN", (long) ATTR_MAX_COLUMN_LEN);
        constants.put("ATTR_EMULATE_PREPARES", (long) ATTR_EMULATE_PREPARES);
        constants.put("ATTR_DEFAULT_FETCH_MODE", (long) ATTR_DEFAULT_FETCH_MODE);
        constants.put("ATTR_DEFAULT_STR_PARAM", (long) ATTR_DEFAULT_STR_PARAM);
        constants.put("ERRMODE_SILENT", (long) ERRMODE_SILENT);
        constants.put("ERRMODE_WARNING", (long) ERRMODE_WARNING);
        constants.put("ERRMODE_EXCEPTION", (long) ERRMODE_EXCEPTION);
        constants.put("CASE_NATURAL", (long) CASE_NATURAL);
        constants.put("CASE_LOWER", (long) CASE_LOWER);
        constants.put("CASE_UPPER", (long) CASE_UPPER);
        constants.put("NULL_NATURAL", (long) NULL_NATURAL);
        constants.put("NULL_EMPTY_STRING", (long) NULL_EMPTY_STRING);
        constants.put("NULL_TO_STRING", (long) NULL_TO_STRING);
        constants.put("ERR_NONE", ERR_NONE);
        constants.put("FETCH_ORI_NEXT", (long) FETCH_ORI_NEXT);
        constants.put("FETCH_ORI_PRIOR", (long) FETCH_ORI_PRIOR);
        constants.put("FETCH_ORI_FIRST", (long) FETCH_ORI_FIRST);
        constants.put("FETCH_ORI_LAST", (long) FETCH_ORI_LAST);
        constants.put("FETCH_ORI_ABS", (long) FETCH_ORI_ABS);
        constants.put("FETCH_ORI_REL", (long) FETCH_ORI_REL);
        constants.put("CURSOR_FWDONLY", (long) CURSOR_FWDONLY);
        constants.put("CURSOR_SCROLL", (long) CURSOR_SCROLL);
        constants.put("SQLITE_DETERMINISTIC", (long) SQLITE_DETERMINISTIC);
        constants.put("SQLITE_ATTR_OPEN_FLAGS", (long) SQLITE_ATTR_OPEN_FLAGS);
        constants.put("SQLITE_OPEN_READONLY", (long) SQLITE_OPEN_READONLY);
        constants.put("SQLITE_OPEN_READWRITE", (long) SQLITE_OPEN_READWRITE);
        constants.put("SQLITE_OPEN_CREATE", (long) SQLITE_OPEN_CREATE);
        constants.put("SQLITE_ATTR_READONLY_STATEMENT", (long) SQLITE_ATTR_READONLY_STATEMENT);
        constants.put("SQLITE_ATTR_EXTENDED_RESULT_CODES", (long) SQLITE_ATTR_EXTENDED_RESULT_CODES);
        constants.put("MYSQL_ATTR_USE_BUFFERED_QUERY", (long) MYSQL_ATTR_USE_BUFFERED_QUERY);
        constants.put("MYSQL_ATTR_LOCAL_INFILE", (long) MYSQL_ATTR_LOCAL_INFILE);
        constants.put("MYSQL_ATTR_INIT_COMMAND", (long) MYSQL_ATTR_INIT_COMMAND);
        constants.put("MYSQL_ATTR_COMPRESS", (long) MYSQL_ATTR_COMPRESS);
        constants.put("MYSQL_ATTR_DIRECT_QUERY", (long) MYSQL_ATTR_DIRECT_QUERY);
        constants.put("MYSQL_ATTR_FOUND_ROWS", (long) MYSQL_ATTR_FOUND_ROWS);
        constants.put("MYSQL_ATTR_IGNORE_SPACE", (long) MYSQL_ATTR_IGNORE_SPACE);
        constants.put("MYSQL_ATTR_SSL_KEY", (long) MYSQL_ATTR_SSL_KEY);
        constants.put("MYSQL_ATTR_SSL_CERT", (long) MYSQL_ATTR_SSL_CERT);
        constants.put("MYSQL_ATTR_SSL_CA", (long) MYSQL_ATTR_SSL_CA);
        constants.put("MYSQL_ATTR_SSL_CAPATH", (long) MYSQL_ATTR_SSL_CAPATH);
        constants.put("MYSQL_ATTR_SSL_CIPHER", (long) MYSQL_ATTR_SSL_CIPHER);
        constants.put("MYSQL_ATTR_SERVER_PUBLIC_KEY", (long) MYSQL_ATTR_SERVER_PUBLIC_KEY);
        constants.put("MYSQL_ATTR_MULTI_STATEMENTS", (long) MYSQL_ATTR_MULTI_STATEMENTS);
        constants.put("MYSQL_ATTR_SSL_VERIFY_SERVER_CERT", (long) MYSQL_ATTR_SSL_VERIFY_SERVER_CERT);
        constants.put("MYSQL_ATTR_LOCAL_INFILE_DIRECTORY", (long) MYSQL_ATTR_LOCAL_INFILE_DIRECTORY);
        return constants;
    }

    static void install(Map<String, B1RequestContext.ClassDef> into) {
        into.put("pdorow", B1BuiltinRegistry.internalClass("PDORow", "You may not create a PDORow manually", List.of()));
        Methods methods = new Methods("PDO");
        methods.add("__construct", 1, "dsn", "username", "password", "options");
        methods.add("connect", 1, "dsn", "username", "password", "options");
        methods.add("beginTransaction", 0);
        methods.add("commit", 0);
        methods.add("errorCode", 0);
        methods.add("errorInfo", 0);
        methods.add("exec", 1, "statement");
        methods.add("getAttribute", 1, "attribute");
        methods.add("getAvailableDrivers", 0);
        methods.add("inTransaction", 0);
        methods.add("lastInsertId", 0, "name");
        methods.add("prepare", 1, "query", "options");
        methods.add("query", 1, "query", "fetchMode", "fetchModeArgs");
        methods.add("quote", 1, "string", "type");
        methods.add("rollBack", 0);
        methods.add("setAttribute", 2, "attribute", "value");
        B1RequestContext.ClassDef pdo = B1Linkage.builtinSubClass("PDO", null, List.of(), methods.table,
                methods.names, constants(), List.of(), 0);
        into.put("pdo", pdo);
        for (String driver : List.of("Mysql", "Sqlite")) {
            Map<String, Object> driverConstants = new LinkedHashMap<>();
            String prefix = driver.toUpperCase(java.util.Locale.ROOT) + "_";
            pdo.link().constants.forEach((name, def) -> {
                if (name.startsWith(prefix)) driverConstants.put(name.substring(prefix.length()), def.value());
            });
            String name = "Pdo\\" + driver;
            into.put(Ascii.lower(name), B1Linkage.builtinSubClass(name, pdo, List.of(), Map.of(), Map.of(),
                    driverConstants, List.of(), 0));
        }

        methods = new Methods("PDOStatement");
        methods.add("bindColumn", 2, "column", "var", "type", "maxLength", "driverOptions");
        methods.add("bindParam", 2, "param", "var", "type", "maxLength", "driverOptions");
        methods.add("bindValue", 2, "param", "value", "type");
        methods.add("closeCursor", 0);
        methods.add("columnCount", 0);
        methods.add("debugDumpParams", 0);
        methods.add("errorCode", 0);
        methods.add("errorInfo", 0);
        methods.add("execute", 0, "params");
        methods.add("fetch", 0, "mode", "cursorOrientation", "cursorOffset");
        methods.add("fetchAll", 0, "mode", "args");
        methods.add("fetchColumn", 0, "column");
        methods.add("fetchObject", 0, "class", "constructorArgs");
        methods.add("getAttribute", 1, "name");
        methods.add("getColumnMeta", 1, "column");
        methods.add("nextRowset", 0);
        methods.add("rowCount", 0);
        methods.add("setAttribute", 2, "attribute", "value");
        methods.add("setFetchMode", 1, "mode", "args");
        methods.add("getIterator", 0);
        B1RequestContext.ClassDef stmt = B1Linkage.builtinSubClass("PDOStatement", null,
                List.of(into.get("iteratoraggregate")), methods.table, methods.names, Map.of(), List.of("queryString"), 0);
        into.put("pdostatement", new B1RequestContext.ClassDef(stmt.name(), stmt.props(), stmt.methods(), Map.of(),
                Map.of("queryString", new B1RequestContext.Property("string", false, false, null, null, 1, true)),
                null, stmt.interfaces(), false, null, stmt.link()));
    }

    private static final class Methods {
        final String owner;
        final Map<String, B1Callable> table = new LinkedHashMap<>();
        final Map<String, String> names = new LinkedHashMap<>();
        Methods(String owner) { this.owner = owner; }
        void add(String name, int min, String... params) {
            String lower = Ascii.lower(name);
            table.put(lower, new Method(owner, name, min, params));
            names.put(lower, name);
        }
    }

    private static boolean[] references(String name, int count) {
        boolean[] refs = new boolean[count];
        if (name.equals("bindParam") || name.equals("bindColumn")) refs[1] = true;
        return refs;
    }

    static final class Method extends B1Callable {
        final String name;
        final boolean connection;
        Method(String owner, String name, int min, String[] params) {
            super(references(name, params.length), params);
            this.name = name;
            connection = owner.equals("PDO");
            display = owner + "::" + name;
            scope = Ascii.lower(owner);
            isStatic = name.equals("getAvailableDrivers") || name.equals("connect");
            variadic = name.equals("fetchAll") || name.equals("setFetchMode") || name.equals("query");
            requiredParams = min;
        }
        @Override public Object invoke0(B1RequestContext ctx, B1Object self) {
            return new Args(ctx, this, 0, OMITTED, OMITTED, null).run(self);
        }
        @Override public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            return new Args(ctx, this, 1, a, OMITTED, null).run(self);
        }
        @Override public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            return new Args(ctx, this, 2, a, b, null).run(self);
        }
        @Override public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            return new Args(ctx, this, args.length, OMITTED, OMITTED, args).run(self);
        }
        @Override Object sparse(B1RequestContext ctx, B1Object self, ShortNamed named) {
            Object[] args = new Object[named.count()];
            for (int i = 0; i < args.length; i++) args[i] = named.at(i);
            return new Args(ctx, this, args.length, OMITTED, OMITTED, args).run(self);
        }
    }

    record Args(B1RequestContext ctx, Method fn, int count, Object first, Object second, Object[] many) {
        Object raw(int i) {
            if (i >= count) return B1Callable.OMITTED;
            return many != null ? many[i] : i == 0 ? first : second;
        }
        Object get(int i) {
            Object v = raw(i);
            return v == B1Callable.OMITTED ? null : v instanceof B1Ref ref ? ref.get() : v;
        }
        int integer(int i, int fallback) {
            return raw(i) == B1Callable.OMITTED ? fallback : (int) CoreArgs.integer(ctx.coreHost(),
                    get(i), fn.display, i + 1, fn.paramName(i));
        }
        byte[] bytes(int i) {
            return CoreArgs.string(ctx.coreHost(), get(i), fn.display, i + 1, fn.paramName(i));
        }
        String string(int i) { return new String(bytes(i), StandardCharsets.UTF_8); }
        B1Array array(int i) {
            if (get(i) instanceof B1Array arr) return arr;
            throw CoreArgs.typeError(ctx.coreHost(), fn.display, i + 1, fn.paramName(i), "array", get(i));
        }
        B1Array nullableArray(int i) {
            Object v = get(i);
            if (v == null) return null;
            if (v instanceof B1Array arr) return arr;
            throw CoreArgs.typeError(ctx.coreHost(), fn.display, i + 1, fn.paramName(i), "?array", v);
        }
        Object[] tail(int start) {
            Object[] values = new Object[Math.max(0, count - start)];
            for (int i = 0; i < values.length; i++) values[i] = get(start + i);
            return values;
        }
        Object run(B1Object self) {
            if (count < fn.requiredParams || !fn.variadic && count > fn.arity()) {
                int n = count < fn.requiredParams ? fn.requiredParams : fn.arity();
                String limit = fn.requiredParams == fn.arity() ? "exactly" : count < n ? "at least" : "at most";
                throw ctx.error("ArgumentCountError", fn.display + "() expects " + limit + " " + n + " argument"
                        + (n == 1 ? "" : "s") + ", " + count + " given");
            }
            return fn.connection ? B1Pdo.connection(this, self) : B1PdoStatement.method(this, self);
        }
    }
}
