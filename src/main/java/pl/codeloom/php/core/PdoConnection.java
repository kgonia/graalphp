package pl.codeloom.php.core;

import org.sqlite.SQLiteConnection;
import org.sqlite.SQLiteException;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;

/** One PDO database handle. JDBC connections and transactions belong to a single PHP request. */
public final class PdoConnection implements AutoCloseable {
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
            if (!filename.isEmpty() && !filename.equals(":memory:") && !filename.startsWith("file:")) {
                try { filename = java.nio.file.Path.of(filename).toAbsolutePath().toUri().toASCIIString(); }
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
        if (socket != null && !socket.isEmpty()) {
            options.setProperty("socketFactory", MysqlDriver.UnixSockets.class.getName());
            options.setProperty(MysqlDriver.UnixSockets.PATH, socket);
        }
        options.setProperty("user", username);
        options.setProperty("password", password);
        String address = host.contains(":") && !host.startsWith("[") ? "[" + host + "]" : host;
        Connection connection = DriverManager.getConnection("jdbc:mariadb://" + address + ":" + port + "/", options);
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
        } catch (SQLException | RuntimeException ex) {
            connection.close();
            throw ex;
        }
    }

    public PreparedStatement prepare(String sql, boolean emulate) throws SQLException {
        if (sqlite) return jdbc.prepareStatement(sql);
        return ((org.mariadb.jdbc.Connection) jdbc).prepareInternal(sql, Statement.RETURN_GENERATED_KEYS,
                ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, !emulate);
    }

    public long exec(String sql) throws SQLException {
        if (sqlite) {
            org.sqlite.core.DB engine = ((SQLiteConnection) jdbc).getDatabase();
            int rc = engine._exec(sql);
            if (rc != 0) engine.throwex(rc);
            return engine.changes();
        }
        try (Statement st = jdbc.createStatement()) {
            boolean rows = st.execute(sql, Statement.RETURN_GENERATED_KEYS);
            generated(st);
            return rows ? 0 : st.getLargeUpdateCount();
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
        try { exec("BEGIN DEFERRED"); }
        catch (SQLException ex) {
            if (ex.getMessage().contains("within a transaction")) return true;
            throw ex;
        }
        exec("ROLLBACK");
        return false;
    }

    public boolean noBackslashEscapes() {
        return !sqlite && (((org.mariadb.jdbc.Connection) jdbc).getContext().getServerStatus() & 512) != 0;
    }

    public String connectionStatus() { return connectionStatus; }

    /** JDBC metadata omits the MySQL protocol flags and byte widths used by PDOStatement::getColumnMeta. */
    org.mariadb.jdbc.client.ColumnDecoder[] describe(String sql) throws SQLException {
        org.mariadb.jdbc.client.Client client = ((org.mariadb.jdbc.Connection) jdbc).getClient();
        org.mariadb.jdbc.export.Prepare prepared = (org.mariadb.jdbc.export.Prepare)
                client.execute(new org.mariadb.jdbc.message.client.PreparePacket(sql), false).getFirst();
        try { return prepared.getColumns(); }
        finally { prepared.close(client); }
    }

    public String serverInfo() throws SQLException { return MysqlDriver.serverInfo((org.mariadb.jdbc.Connection) jdbc); }

    public String serverVersion() throws SQLException { return jdbc.getMetaData().getDatabaseProductVersion(); }
    public String clientVersion() throws SQLException {
        return sqlite ? serverVersion() : jdbc.getMetaData().getDriverVersion();
    }
    public boolean autoCommit() throws SQLException { return jdbc.getAutoCommit(); }
    public void autoCommit(boolean value) throws SQLException { jdbc.setAutoCommit(value); }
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
    }

    @Override public void close() throws SQLException { jdbc.close(); }
}
