package pl.codeloom.php.core;

import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteException;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Calendar;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.function.Consumer;

/** One PDO database handle. JDBC connections and transactions belong to a single PHP request. */
public final class PdoConnection implements AutoCloseable {
    private static final byte[] BEGIN_DEFERRED = "BEGIN DEFERRED".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] ROLLBACK_SQL = "ROLLBACK".getBytes(StandardCharsets.US_ASCII);

    private final Connection jdbc;
    public final boolean sqlite;
    private String connectionStatus;
    private String insertId = "0";

    private PdoConnection(Connection jdbc, boolean sqlite) {
        this.jdbc = jdbc;
        this.sqlite = sqlite;
    }

    public static PdoConnection open(String dsn, String username, String password, Properties options) throws SQLException {
        if (dsn.startsWith("sqlite:")) {
            String filename = dsn.substring(7);
            if (!filename.isEmpty() && !filename.equals(":memory:")) {
                try { filename = java.nio.file.Path.of(filename).toAbsolutePath().toString(); }
                catch (java.nio.file.InvalidPathException ex) { throw new SQLException("unable to open database file", "HY000", 14, ex); }
            }
            return new PdoConnection(DriverManager.getConnection("jdbc:sqlite:" + filename, options), true);
        }
        Map<String, String> fields = new HashMap<>();
        for (String part : dsn.substring(6).split(";")) {
            int eq = part.indexOf('=');
            if (eq > 0) fields.put(part.substring(0, eq).trim(), part.substring(eq + 1));
        }
        String host = fields.getOrDefault("host", "localhost");
        String port = fields.getOrDefault("port", "3306");
        if (!host.matches("[a-zA-Z0-9._:\\[\\]%-]+") || !port.matches("[0-9]{1,5}"))
            throw new SQLException("Invalid MySQL host or port", "HY000", 2002);
        String socket = fields.get("unix_socket");
        String connectHost = host;
        if (socket != null && !socket.isEmpty()) {
            options.setProperty("socketFactory", MysqlDriver.UnixSockets.class.getName());
            options.setProperty(MysqlDriver.UnixSockets.PATH, socket);
        } else {
            String lookupHost = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
            try {
                connectHost = InetAddress.getByName(lookupHost).getHostAddress();
            } catch (UnknownHostException ex) {
                throw new SQLException("php_network_getaddresses: getaddrinfo for " + host
                        + " failed: Name or service not known", "HY000", 2002, ex);
            }
        }
        options.setProperty("user", username);
        options.setProperty("password", password);
        String address = connectHost.contains(":") && !connectHost.startsWith("[") ? "[" + connectHost + "]" : connectHost;
        Connection connection;
        try {
            connection = DriverManager.getConnection("jdbc:mariadb://" + address + ":" + port + "/", options);
        } catch (SQLException ex) {
            throw connectFailure(ex);
        }
        try {
            String db = fields.get("dbname");
            if (db != null && !db.isEmpty()) connection.setCatalog(db);
            String charset = fields.get("charset");
            if (charset != null && !charset.isEmpty()) {
                if (!charset.matches("[a-zA-Z0-9_]+")) throw new SQLException("Invalid character set", "HY000", 2019);
                try (Statement statement = connection.createStatement()) { statement.execute("SET NAMES " + charset); }
            }
            PdoConnection result = new PdoConnection(connection, false);
            result.connectionStatus = socket == null || socket.isEmpty() ? host + " via TCP/IP" : "Localhost via UNIX socket";
            return result;
        } catch (SQLException ex) {
            connection.close();
            throw connectFailure(ex);
        } catch (RuntimeException ex) {
            connection.close();
            throw ex;
        }
    }

    private static SQLException connectFailure(SQLException ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            String message = switch (cause) {
                case ConnectException ignored -> "Connection refused";
                case SocketTimeoutException ignored -> "Connection timed out";
                case NoRouteToHostException ignored -> "No route to host";
                case MysqlDriver.UnixSockets.Missing ignored -> "No such file or directory";
                default -> null;
            };
            if (message != null) return new SQLException(message, "HY000", 2002, ex);
        }
        if (ex.getErrorCode() > 0 && ex.getSQLState() != null && !ex.getSQLState().startsWith("08")) {
            String message = ex.getMessage().replaceFirst("^\\(conn=\\d+\\) ", "");
            return new SQLException(message, ex.getSQLState(), ex.getErrorCode(), ex);
        }
        return new SQLException(ex.getMessage(), "HY000", 2002, ex);
    }

    int statusBefore() {
        return sqlite ? 0 : ((org.mariadb.jdbc.Connection) jdbc).getContext().getServerStatus();
    }

    void restoreStatus(int before) {
        if (!sqlite) {
            org.mariadb.jdbc.client.Context ctx = ((org.mariadb.jdbc.Connection) jdbc).getContext();
            ctx.setServerStatus((ctx.getServerStatus() & ~1) | (before & 1));
        }
    }

    private static String asciiMask(byte[] sql) {
        byte[] masked = sql.clone();
        for (int i = 0; i < masked.length; i++) {
            if (masked[i] < 0) masked[i] = 'x';
        }
        return new String(masked, StandardCharsets.US_ASCII);
    }

    org.sqlite.core.SafeStmtPtr sqlitePrepare(byte[] sql) throws SQLException {
        org.sqlite.core.DB db = ((SQLiteConnection) jdbc).getDatabase();
        synchronized (db) {
            long raw = SqliteBridge.prepare(db, sql);
            if (raw == 0) return null;
            org.sqlite.core.SafeStmtPtr ptr = new org.sqlite.core.SafeStmtPtr(db, raw);
            SqliteBridge.track(db, ptr);
            return ptr;
        }
    }

    void sqliteBind(org.sqlite.core.SafeStmtPtr ptr, int pos, Object value) throws SQLException {
        if (ptr == null) return;
        int rc = ptr.safeRunInt((db, p) -> SqliteBridge.bind(db, p, pos, value));
        if (rc != 0) ((SQLiteConnection) jdbc).getDatabase().throwex(rc);
    }

    Object[] sqliteReadRow(org.sqlite.core.SafeStmtPtr ptr, int count) throws SQLException {
        return ptr.safeRun((db, p) -> {
            Object[] values = new Object[count];
            for (int i = 0; i < count; i++) {
                int type = db.column_type(p, i);
                values[i] = switch (type) {
                    case 1 -> db.column_long(p, i);
                    case 2 -> db.column_double(p, i);
                    case 3 -> SqliteBridge.columnText(db, p, i);
                    case 4 -> {
                        byte[] blob = db.column_blob(p, i);
                        yield blob == null ? new byte[0] : blob;
                    }
                    default -> null;
                };
            }
            return values;
        });
    }

    SQLException sqliteError(int rc) {
        try {
            ((SQLiteConnection) jdbc).getDatabase().throwex(rc);
            return new SQLException("SQLite error " + rc, "HY000", rc & 255);
        } catch (SQLException ex) {
            return ex;
        }
    }

    long sqliteChanges() throws SQLException {
        return ((SQLiteConnection) jdbc).getDatabase().changes();
    }

    public PreparedStatement prepare(byte[] sql, boolean emulate) throws SQLException {
        if (sqlite) throw new UnsupportedOperationException();
        int before = statusBefore();
        try {
            org.mariadb.jdbc.Connection conn = (org.mariadb.jdbc.Connection) jdbc;
            String utf8 = new String(sql, StandardCharsets.UTF_8);
            boolean exactUtf8 = Arrays.equals(utf8.getBytes(StandardCharsets.UTF_8), sql);
            if (emulate) {
                String template = exactUtf8 ? utf8 : asciiMask(sql);
                PreparedStatement ps = conn.prepareInternal(template, Statement.RETURN_GENERATED_KEYS,
                        ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, false);
                if (!exactUtf8 && ps instanceof org.mariadb.jdbc.ClientPreparedStatement cps) {
                    byte[] query = MysqlBridge.parserQuery(cps);
                    System.arraycopy(sql, 0, query, 0, sql.length);
                }
                return ps;
            }
            if (exactUtf8) {
                return conn.prepareInternal(utf8, Statement.RETURN_GENERATED_KEYS,
                        ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, true);
            }
            org.mariadb.jdbc.BasePreparedStatement bps = (org.mariadb.jdbc.BasePreparedStatement) conn.prepareInternal(
                    "SELECT 1", Statement.RETURN_GENERATED_KEYS, ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, true);
            try {
                conn.getClient().execute(new MysqlBridge.RawPrepare(sql), bps, false);
                return bps;
            } catch (SQLException | RuntimeException ex) {
                bps.close();
                throw ex;
            }
        } finally {
            restoreStatus(before);
        }
    }

    static void bindMysqlRawString(PreparedStatement statement, int pos1Based, byte[] bytes) {
        ((org.mariadb.jdbc.BasePreparedStatement) statement).setParameter(pos1Based - 1,
                new org.mariadb.jdbc.codec.Parameter<>(MysqlBridge.RAW_STRING_CODEC, bytes));
    }

    static org.mariadb.jdbc.client.ColumnDecoder[] mysqlResultFields(ResultSet rows) {
        return MysqlBridge.resultFields(rows);
    }

    static boolean mysqlBinaryRows(ResultSet rows) {
        return MysqlBridge.isBinaryRows(rows);
    }

    public long exec(byte[] sql) throws SQLException {
        if (sqlite) {
            org.sqlite.core.DB engine = ((SQLiteConnection) jdbc).getDatabase();
            int rc = SqliteBridge.exec(engine, sql);
            if (rc != 0) engine.throwex(rc);
            return engine.changes();
        }
        int before = statusBefore();
        org.mariadb.jdbc.Connection conn = (org.mariadb.jdbc.Connection) jdbc;
        try (org.mariadb.jdbc.Statement st = conn.createStatement()) {
            List<org.mariadb.jdbc.client.Completion> completions = conn.getClient().execute(
                    new MysqlBridge.RawQuery(sql), st, true);
            long affected = 0;
            boolean hasRows = false;
            insertId = "0";
            for (org.mariadb.jdbc.client.Completion completion : completions) {
                if (completion instanceof org.mariadb.jdbc.client.result.Result result) {
                    hasRows = true;
                    result.close();
                } else if (completion instanceof org.mariadb.jdbc.message.server.OkPacket ok) {
                    affected = ok.getAffectedRows();
                    insertId = Long.toUnsignedString(ok.getLastInsertId());
                }
            }
            return hasRows ? 0 : affected;
        } catch (SQLException ex) {
            restoreStatus(before);
            throw ex;
        }
    }

    public void generated(Statement statement) throws SQLException {
        if (sqlite) return;
        try (ResultSet keys = statement.getGeneratedKeys()) {
            insertId = keys.next() ? keys.getString(1) : "0";
        }
    }

    public String lastInsertId() throws SQLException {
        if (!sqlite) return insertId;
        try (Statement s = jdbc.createStatement(); ResultSet r = s.executeQuery("SELECT last_insert_rowid()")) {
            r.next();
            return r.getString(1);
        }
    }

    public boolean inTransaction() throws SQLException {
        if (!sqlite) return (((org.mariadb.jdbc.Connection) jdbc).getContext().getServerStatus() & 1) != 0;
        // JDBC's autoCommit flag cannot see BEGIN, SAVEPOINT or an implicit rollback issued by user SQL.
        // A deferred BEGIN acquires no lock and succeeds only when SQLite is in autocommit mode.
        try { exec(BEGIN_DEFERRED); }
        catch (SQLException ex) {
            if (ex.getMessage().contains("within a transaction")) return true;
            throw ex;
        }
        exec(ROLLBACK_SQL);
        return false;
    }

    public boolean noBackslashEscapes() {
        return !sqlite && (((org.mariadb.jdbc.Connection) jdbc).getContext().getServerStatus() & 512) != 0;
    }

    public String connectionStatus() { return connectionStatus; }

    /** JDBC metadata omits the MySQL protocol flags and byte widths used by PDOStatement::getColumnMeta. */
    org.mariadb.jdbc.client.ColumnDecoder[] describe(byte[] sql) throws SQLException {
        int before = statusBefore();
        try {
            org.mariadb.jdbc.client.Client client = ((org.mariadb.jdbc.Connection) jdbc).getClient();
            org.mariadb.jdbc.export.Prepare prepared = (org.mariadb.jdbc.export.Prepare)
                    client.execute(new MysqlBridge.RawPrepare(sql), false).getFirst();
            try { return prepared.getColumns(); }
            finally { prepared.close(client); }
        } finally {
            restoreStatus(before);
        }
    }

    public String serverInfo() throws SQLException {
        int before = statusBefore();
        try { return MysqlDriver.serverInfo((org.mariadb.jdbc.Connection) jdbc); }
        catch (SQLException ex) { restoreStatus(before); throw ex; }
    }

    public String serverVersion() throws SQLException { return jdbc.getMetaData().getDatabaseProductVersion(); }
    public String clientVersion() throws SQLException {
        return sqlite ? serverVersion() : jdbc.getMetaData().getDriverVersion();
    }
    public boolean autoCommit() throws SQLException { return jdbc.getAutoCommit(); }
    public void autoCommit(boolean value) throws SQLException {
        int before = statusBefore();
        try { jdbc.setAutoCommit(value); }
        catch (SQLException ex) { restoreStatus(before); throw ex; }
    }
    public void timeout(long seconds) throws SQLException {
        ((SQLiteConnection) jdbc).setBusyTimeout((int) Math.clamp(seconds * 1000, 0, Integer.MAX_VALUE));
    }

    public record Error(String state, Integer number, String detail) {
        public static Error from(SQLException ex) {
            String state = ex.getSQLState() == null ? "HY000" : ex.getSQLState();
            int code = ex.getErrorCode();
            String message = ex.getMessage();
            if (ex instanceof SQLiteException) {
                code &= 255;
                state = code == 19 ? "23000" : "HY000";
                int start = message.indexOf(" (");
                if (start >= 0 && message.endsWith(")")) message = message.substring(start + 2, message.length() - 1);
            } else {
                message = message.replaceFirst("^\\(conn=\\d+\\) ", "");
            }
            return new Error(state, code, message);
        }

        public String message() {
            String label = switch (state) {
                case "23000" -> "Integrity constraint violation";
                case "HY093" -> "Invalid parameter number";
                case "IM001" -> "Driver does not support this function";
                case "42000" -> "Syntax error or access violation";
                case "42S02" -> "Base table or view not found";
                case "42S22" -> "Column not found";
                case "28000" -> "Invalid authorization specification";
                case "08006" -> "Connection failure";
                default -> "General error";
            };
            return "SQLSTATE[" + state + "]: " + label + ": " + (number == null || number == 0 ? "" : number + " ") + detail;
        }

        public String connectMessage() {
            int code = number == null ? 0 : number;
            return "SQLSTATE[HY000] [" + code + "] " + detail;
        }
    }

    @Override public void close() throws SQLException { jdbc.close(); }

    private static final class SqliteBridge {
        private static final Method EXEC_UTF8;
        private static final Method PREPARE_UTF8;
        private static final Method BIND_NULL;
        private static final Method BIND_LONG;
        private static final Method BIND_DOUBLE;
        private static final Method BIND_TEXT_UTF8;
        private static final Method BIND_BLOB;
        private static final Method COL_TEXT_UTF8;
        private static final Field DB_STMTS;

        static {
            try {
                Class<?> nativeDb = org.sqlite.core.NativeDB.class;
                EXEC_UTF8 = accessible(nativeDb.getDeclaredMethod("_exec_utf8", byte[].class));
                PREPARE_UTF8 = accessible(nativeDb.getDeclaredMethod("prepare_utf8", byte[].class));
                BIND_NULL = accessible(nativeDb.getDeclaredMethod("bind_null", long.class, int.class));
                BIND_LONG = accessible(nativeDb.getDeclaredMethod("bind_long", long.class, int.class, long.class));
                BIND_DOUBLE = accessible(nativeDb.getDeclaredMethod("bind_double", long.class, int.class, double.class));
                BIND_TEXT_UTF8 = accessible(nativeDb.getDeclaredMethod("bind_text_utf8", long.class, int.class, byte[].class));
                BIND_BLOB = accessible(nativeDb.getDeclaredMethod("bind_blob", long.class, int.class, byte[].class));
                COL_TEXT_UTF8 = accessible(nativeDb.getDeclaredMethod("column_text_utf8", long.class, int.class));
                DB_STMTS = org.sqlite.core.DB.class.getDeclaredField("stmts");
                DB_STMTS.setAccessible(true);
            } catch (ReflectiveOperationException ex) {
                throw new ExceptionInInitializerError(ex);
            }
        }

        private static Method accessible(Method m) {
            m.setAccessible(true);
            return m;
        }

        static int exec(org.sqlite.core.DB db, byte[] sql) throws SQLException {
            return (int) runSqlite(EXEC_UTF8, db, sql);
        }

        static long prepare(org.sqlite.core.DB db, byte[] sql) throws SQLException {
            return (long) runSqlite(PREPARE_UTF8, db, sql);
        }

        @SuppressWarnings("unchecked")
        static void track(org.sqlite.core.DB db, org.sqlite.core.SafeStmtPtr ptr) {
            try {
                ((Set<org.sqlite.core.SafeStmtPtr>) DB_STMTS.get(db)).add(ptr);
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException(ex);
            }
        }

        static int bind(org.sqlite.core.DB db, long ptr, int pos, Object value) throws SQLException {
            return switch (value) {
                case null -> (int) runSqlite(BIND_NULL, db, ptr, pos);
                case Long n -> (int) runSqlite(BIND_LONG, db, ptr, pos, n);
                case Double d -> (int) runSqlite(BIND_DOUBLE, db, ptr, pos, d);
                case PdoCursor.Lob lob -> (int) runSqlite(BIND_BLOB, db, ptr, pos, lob.bytes());
                case byte[] bytes -> (int) runSqlite(BIND_TEXT_UTF8, db, ptr, pos, bytes);
                default -> throw new SQLException("Unsupported SQLite binding: " + value.getClass());
            };
        }

        static byte[] columnText(org.sqlite.core.DB db, long ptr, int col) throws SQLException {
            ByteBuffer bb = (ByteBuffer) runSqlite(COL_TEXT_UTF8, db, ptr, col);
            if (bb == null) return new byte[0];
            byte[] bytes = new byte[bb.remaining()];
            bb.get(bytes);
            return bytes;
        }

        private static Object runSqlite(Method method, Object target, Object... args) throws SQLException {
            try {
                return method.invoke(target, args);
            } catch (InvocationTargetException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof SQLException sql) throw sql;
                if (cause instanceof RuntimeException rt) throw rt;
                if (cause instanceof java.lang.Error err) throw err;
                throw new SQLException(cause);
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    private static final class MysqlBridge {
        static final org.mariadb.jdbc.plugin.Codec<byte[]> RAW_STRING_CODEC = new org.mariadb.jdbc.plugin.Codec<>() {
            @Override public String className() { return "byte[]"; }
            @Override public boolean canDecode(org.mariadb.jdbc.client.ColumnDecoder column, Class<?> type) { return false; }
            @Override public boolean canEncode(Object value) { return value instanceof byte[]; }
            @Override
            public byte[] decodeText(org.mariadb.jdbc.client.ReadableByteBuf buf, org.mariadb.jdbc.client.util.MutableInt length,
                                     org.mariadb.jdbc.client.ColumnDecoder column, Calendar cal,
                                     org.mariadb.jdbc.client.Context context) {
                throw new UnsupportedOperationException();
            }
            @Override
            public byte[] decodeBinary(org.mariadb.jdbc.client.ReadableByteBuf buf, org.mariadb.jdbc.client.util.MutableInt length,
                                       org.mariadb.jdbc.client.ColumnDecoder column, Calendar cal,
                                       org.mariadb.jdbc.client.Context context) {
                throw new UnsupportedOperationException();
            }
            @Override
            public void encodeText(org.mariadb.jdbc.client.socket.Writer encoder, org.mariadb.jdbc.client.Context context,
                                   Object value, Calendar cal, Long maxLength) throws IOException {
                byte[] b = (byte[]) value;
                int len = maxLength == null ? b.length : Math.min(b.length, maxLength.intValue());
                encoder.writeByte('\'');
                encoder.writeBytesEscaped(b, len, (context.getServerStatus() & 512) != 0);
                encoder.writeByte('\'');
            }
            @Override
            public void encodeBinary(org.mariadb.jdbc.client.socket.Writer encoder, org.mariadb.jdbc.client.Context context,
                                     Object value, Calendar cal, Long maxLength) throws IOException {
                byte[] b = (byte[]) value;
                int len = maxLength == null ? b.length : Math.min(b.length, maxLength.intValue());
                encoder.writeLength(len);
                encoder.writeBytes(b, 0, len);
            }
            @Override public int getBinaryEncodeType() { return org.mariadb.jdbc.client.DataType.VARSTRING.get(); }
        };

        private static final Field CPS_PARSER;
        private static final Field RESULT_META;
        private static final Field RESULT_DECODER;

        static {
            try {
                CPS_PARSER = org.mariadb.jdbc.ClientPreparedStatement.class.getDeclaredField("parser");
                CPS_PARSER.setAccessible(true);
                RESULT_META = org.mariadb.jdbc.client.result.Result.class.getDeclaredField("metadataList");
                RESULT_META.setAccessible(true);
                RESULT_DECODER = org.mariadb.jdbc.client.result.Result.class.getDeclaredField("rowDecoder");
                RESULT_DECODER.setAccessible(true);
            } catch (ReflectiveOperationException ex) {
                throw new ExceptionInInitializerError(ex);
            }
        }

        static byte[] parserQuery(org.mariadb.jdbc.ClientPreparedStatement cps) {
            try {
                return ((org.mariadb.jdbc.util.ClientParser) CPS_PARSER.get(cps)).getQuery();
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException(ex);
            }
        }

        static org.mariadb.jdbc.client.ColumnDecoder[] resultFields(ResultSet rows) {
            if (!(rows instanceof org.mariadb.jdbc.client.result.Result res)) return null;
            try {
                return (org.mariadb.jdbc.client.ColumnDecoder[]) RESULT_META.get(res);
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException(ex);
            }
        }

        static boolean isBinaryRows(ResultSet rows) {
            if (!(rows instanceof org.mariadb.jdbc.client.result.Result res)) return false;
            try {
                Object decoder = RESULT_DECODER.get(res);
                return decoder != null && decoder.getClass().getSimpleName().startsWith("Binary");
            } catch (IllegalAccessException ex) {
                throw new IllegalStateException(ex);
            }
        }

        record RawQuery(byte[] sql) implements org.mariadb.jdbc.message.ClientMessage {
            @Override
            public int encode(org.mariadb.jdbc.client.socket.Writer writer, org.mariadb.jdbc.client.Context context)
                    throws IOException {
                writer.initPacket();
                writer.writeByte(0x03);
                writer.writeBytes(sql);
                writer.flush();
                return 1;
            }
        }

        record RawPrepare(byte[] sql) implements org.mariadb.jdbc.message.ClientMessage {
            @Override
            public int encode(org.mariadb.jdbc.client.socket.Writer writer, org.mariadb.jdbc.client.Context context)
                    throws IOException {
                writer.initPacket();
                writer.writeByte(0x16);
                writer.writeBytes(sql);
                writer.flush();
                return 1;
            }

            @Override
            public org.mariadb.jdbc.client.Completion readPacket(
                    org.mariadb.jdbc.Statement stmt, int fetchSize, long maxRows, int resultSetConcurrency,
                    int resultSetType, boolean closeOnCompletion, org.mariadb.jdbc.client.socket.Reader reader,
                    org.mariadb.jdbc.client.socket.Writer writer, org.mariadb.jdbc.client.Context context,
                    org.mariadb.jdbc.export.ExceptionFactory exceptionFactory,
                    org.mariadb.jdbc.client.util.ClosableLock lock, boolean traceEnable,
                    org.mariadb.jdbc.message.ClientMessage message, Consumer<String> redirectFct)
                    throws IOException, SQLException {
                org.mariadb.jdbc.client.ReadableByteBuf buf = reader.readReusablePacket(traceEnable);
                if (buf.getUnsignedByte() == 0xFF) {
                    org.mariadb.jdbc.message.server.ErrorPacket ep = new org.mariadb.jdbc.message.server.ErrorPacket(buf, context);
                    throw exceptionFactory.withSql(description()).create(ep.getMessage(), ep.getSqlState(), ep.getErrorCode());
                }
                org.mariadb.jdbc.message.server.PrepareResultPacket res =
                        new org.mariadb.jdbc.message.server.PrepareResultPacket(buf, reader, context);
                if (stmt instanceof org.mariadb.jdbc.BasePreparedStatement bps) bps.setPrepareResult(res);
                return res;
            }
        }
    }
}
