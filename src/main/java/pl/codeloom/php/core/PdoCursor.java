package pl.codeloom.php.core;

import org.sqlite.core.DB;
import org.sqlite.core.SafeStmtPtr;

import java.nio.charset.StandardCharsets;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A reusable prepared statement. Rows are stepped on demand, including SQLite's dynamically typed values. */
public final class PdoCursor implements AutoCloseable {
    public record Lob(byte[] bytes) {}

    private static final byte[] EXPLAIN_PREFIX = "EXPLAIN ".getBytes(StandardCharsets.US_ASCII);

    private final PdoConnection connection;
    private final PreparedStatement statement;
    private final SafeStmtPtr sqlitePtr;
    public final List<String> parameters;
    private final byte[] jdbcSql;
    private org.mariadb.jdbc.client.ColumnDecoder[] mysqlColumns;
    private org.mariadb.jdbc.client.ColumnDecoder[] resultFields;
    private boolean binaryRows;
    private ResultSet rows;
    private boolean sqliteRowReady;
    private boolean sqliteFirstConsumed;
    private String[] names = new String[0];
    private long affected;

    public PdoCursor(PdoConnection connection, byte[] query, boolean emulate, boolean buffered) throws SQLException {
        this.connection = connection;
        PdoSql parsed = PdoSql.parse(query, !connection.sqlite);
        if (connection.sqlite) {
            // sqlite3_bind_parameter_index assigns one slot to all occurrences of the same name.
            List<String> slots = new ArrayList<>();
            for (String name : parsed.parameters()) if (name.isEmpty() || !slots.contains(name)) slots.add(name);
            parameters = List.copyOf(slots);
            jdbcSql = query;
            sqlitePtr = connection.sqlitePrepare(query);
            statement = null;
        } else {
            parameters = parsed.parameters();
            if (parameters.contains("") && parameters.stream().anyMatch(s -> !s.isEmpty()))
                throw new SQLException("mixed named and positional parameters", "HY093");
            jdbcSql = parsed.jdbc();
            statement = connection.prepare(jdbcSql, emulate);
            if (!buffered) statement.setFetchSize(1);
            sqlitePtr = null;
        }
    }

    public void resetBindings() throws SQLException {
        closeCursor();
        if (connection.sqlite) {
            if (sqlitePtr != null && !sqlitePtr.isClosed()) {
                sqlitePtr.safeRunInt(DB::clear_bindings);
            }
            return;
        }
        statement.clearParameters();
    }

    public void bind(Object key, Object value) throws SQLException {
        if (key instanceof Long n && n >= 0 && n < parameters.size()) {
            bindAt(n.intValue() + 1, value);
            return;
        }
        boolean found = false;
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).equals(key)) {
                bindAt(i + 1, value);
                found = true;
            }
        }
        if (!found) throw new SQLException(connection.sqlite ? "column index out of range" : "parameter was not defined",
                connection.sqlite ? "HY000" : "HY093", connection.sqlite ? 25 : 0);
    }

    private void bindAt(int pos1Based, Object value) throws SQLException {
        if (connection.sqlite) {
            connection.sqliteBind(sqlitePtr, pos1Based, value);
            return;
        }
        switch (value) {
            case null -> statement.setNull(pos1Based, Types.NULL);
            case Long n -> statement.setLong(pos1Based, n);
            case Double d -> statement.setDouble(pos1Based, d);
            case Lob lob -> statement.setBytes(pos1Based, lob.bytes());
            case byte[] bytes -> PdoConnection.bindMysqlRawString(statement, pos1Based, bytes);
            default -> statement.setObject(pos1Based, value);
        }
    }

    public void execute() throws SQLException {
        if (connection.sqlite) {
            sqliteRowReady = false;
            sqliteFirstConsumed = false;
            if (sqlitePtr == null) {
                names = new String[0];
                affected = 0;
                return;
            }
            sqlitePtr.safeRunInt(DB::reset);
            int rc = sqlitePtr.safeRunInt(DB::step);
            int code = rc & 0xFF;
            if (code == 100) {
                names = sqlitePtr.safeRun(DB::column_names);
                affected = 0;
                sqliteRowReady = true;
                return;
            }
            if (code == 101) {
                int cols = sqlitePtr.safeRunInt(DB::column_count);
                names = cols > 0 ? sqlitePtr.safeRun(DB::column_names) : new String[0];
                sqlitePtr.safeRunInt(DB::reset);
                affected = cols > 0 ? 0 : connection.sqliteChanges();
                return;
            }
            SQLException err = connection.sqliteError(rc);
            sqlitePtr.safeRunInt(DB::reset);
            throw err;
        }
        int before = connection.statusBefore();
        try {
            updateResult(statement.execute());
        } catch (SQLException ex) {
            connection.restoreStatus(before);
            throw ex;
        }
    }

    public boolean nextRowset() throws SQLException {
        int before = connection.statusBefore();
        try {
            boolean result = statement.getMoreResults();
            if (!result && statement.getUpdateCount() == -1) return false;
            updateResult(result);
            return true;
        } catch (SQLException ex) {
            connection.restoreStatus(before);
            throw ex;
        }
    }

    private void updateResult(boolean hasRows) throws SQLException {
        mysqlColumns = null;
        resultFields = null;
        rows = null;
        affected = hasRows ? 0 : Math.max(0, statement.getLargeUpdateCount());
        connection.generated(statement);
        if (hasRows) {
            rows = statement.getResultSet();
            resultFields = PdoConnection.mysqlResultFields(rows);
            binaryRows = PdoConnection.mysqlBinaryRows(rows);
            ResultSetMetaData meta = rows.getMetaData();
            names = new String[meta.getColumnCount()];
            for (int i = 0; i < names.length; i++) {
                names[i] = meta.getColumnLabel(i + 1);
            }
            if (rows instanceof org.mariadb.jdbc.client.result.CompleteResult complete && complete.last()) {
                affected = complete.getRow();
                complete.beforeFirst();
            }
        } else {
            names = new String[0];
        }
    }

    /** SQLite's compiled transaction instructions distinguish a writing CTE or PRAGMA from a read. */
    public boolean sqliteReadOnly() throws SQLException {
        int pos = skipLeadingWs(jdbcSql, 0);
        if (startsWithIgnoreCase(jdbcSql, pos, "EXPLAIN ")) pos = skipLeadingWs(jdbcSql, pos + 8);
        if (startsWithIgnoreCase(jdbcSql, pos, "QUERY PLAN ")) pos = pos + 11;
        byte[] explain = new byte[EXPLAIN_PREFIX.length + (jdbcSql.length - pos)];
        System.arraycopy(EXPLAIN_PREFIX, 0, explain, 0, EXPLAIN_PREFIX.length);
        System.arraycopy(jdbcSql, pos, explain, EXPLAIN_PREFIX.length, jdbcSql.length - pos);
        SafeStmtPtr plan = connection.sqlitePrepare(explain);
        if (plan == null) return true;
        try {
            while ((plan.safeRunInt(DB::step) & 0xFF) == 100) {
                boolean writes = plan.safeRun((db, p) -> {
                    String op = db.column_text(p, 1);
                    return op != null && (op.equals("Transaction") && db.column_int(p, 3) != 0
                            || op.equals("Vacuum")
                            || op.equals("JournalMode") && db.column_int(p, 4) >= 0);
                });
                if (writes) return false;
            }
            return true;
        } finally {
            if (!plan.isClosed()) plan.close();
        }
    }

    private static int skipLeadingWs(byte[] bytes, int i) {
        while (i < bytes.length && (bytes[i] & 0xFF) <= ' ') i++;
        return i;
    }

    private static boolean startsWithIgnoreCase(byte[] bytes, int offset, String ascii) {
        if (offset + ascii.length() > bytes.length) return false;
        for (int i = 0; i < ascii.length(); i++) {
            int b = bytes[offset + i] & 0xFF;
            if (b >= 'a' && b <= 'z') b -= 'a' - 'A';
            if (b != ascii.charAt(i)) return false;
        }
        return true;
    }

    public String[] names() { return names; }
    public long rowCount() { return affected; }

    public Object[] next() throws SQLException {
        if (connection.sqlite) {
            if (!sqliteRowReady || sqlitePtr == null) return null;
            if (!sqliteFirstConsumed) {
                sqliteFirstConsumed = true;
            } else {
                int rc = sqlitePtr.safeRunInt(DB::step);
                int code = rc & 0xFF;
                if (code == 101) {
                    sqliteRowReady = false;
                    sqlitePtr.safeRunInt(DB::reset);
                    return null;
                }
                if (code != 100) {
                    SQLException err = connection.sqliteError(rc);
                    sqliteRowReady = false;
                    sqlitePtr.safeRunInt(DB::reset);
                    throw err;
                }
            }
            return connection.sqliteReadRow(sqlitePtr, names.length);
        }
        int before = connection.statusBefore();
        try {
            if (rows == null || !rows.next()) return null;
            Object[] values = new Object[names.length];
            for (int i = 0; i < values.length; i++) {
                values[i] = mysqlColumnValue(i + 1, resultFields != null && i < resultFields.length ? resultFields[i] : null);
            }
            return values;
        } catch (SQLException ex) {
            connection.restoreStatus(before);
            throw ex;
        }
    }

    private Object mysqlColumnValue(int col, org.mariadb.jdbc.client.ColumnDecoder field) throws SQLException {
        if (field != null) {
            return switch (field.getType()) {
                case NULL -> null;
                case BLOB, TINYBLOB, MEDIUMBLOB, LONGBLOB, GEOMETRY, VARSTRING, VARCHAR, STRING -> rows.getBytes(col);
                case DATE, TIME, DATETIME, TIMESTAMP, NEWDATE, DECIMAL, OLDDECIMAL, ENUM, SET, JSON -> rows.getString(col);
                case YEAR -> {
                    int y = rows.getInt(col);
                    yield rows.wasNull() ? null : String.format(Locale.ROOT, field.getColumnLength() == 2 ? "%02d" : "%04d", y);
                }
                case BIT -> {
                    long bits = rows.getLong(col);
                    yield rows.wasNull() ? null : bits >= 0 ? bits : Long.toUnsignedString(bits);
                }
                case FLOAT -> {
                    if (binaryRows) {
                        float f = rows.getFloat(col);
                        yield rows.wasNull() ? null : MysqlWire.floatToDouble(f, field.getDecimals());
                    }
                    String s = rows.getString(col);
                    yield s == null ? null : Double.parseDouble(s);
                }
                case DOUBLE -> {
                    double d = rows.getDouble(col);
                    yield rows.wasNull() ? null : d;
                }
                default -> {
                    if ((field.getFlags() & 64) != 0) {
                        if (!binaryRows) yield rows.getString(col);
                        Object raw = rows.getObject(col);
                        if (raw == null) yield null;
                        String digits = raw.toString();
                        long width = field.getColumnLength();
                        if (digits.length() >= width) yield digits;
                        yield "0".repeat((int) width - digits.length()) + digits;
                    }
                    yield normalizeNumber(rows.getObject(col));
                }
            };
        }
        return normalizeNumber(rows.getObject(col));
    }

    private static Object normalizeNumber(Object value) {
        return switch (value) {
            case Byte n -> n.longValue();
            case Short n -> n.longValue();
            case Integer n -> n.longValue();
            case Float n -> n.doubleValue();
            case Boolean b -> b ? 1L : 0L;
            case java.math.BigInteger n -> n.bitLength() < 64 ? n.longValue() : n.toString();
            case null, default -> value;
        };
    }

    public record Column(String nativeType, int paramType, String declared, String table, List<String> flags,
                         String name, long length, long precision) {}

    public Column metadata(int i) throws SQLException {
        if (i < 0 || i >= names.length) return null;
        if (connection.sqlite) {
            if (sqlitePtr == null) return null;
            int type = sqlitePtr.safeRunInt((db, p) -> db.column_type(p, i));
            String nativeType = switch (type) { case 1 -> "integer"; case 2 -> "double"; case 3 -> "string";
                case 4 -> "string"; default -> "null"; };
            return new Column(nativeType, type == 1 ? 1 : type == 5 ? 0 : 2,
                    sqlitePtr.safeRun((db, p) -> db.column_decltype(p, i)),
                    sqlitePtr.safeRun((db, p) -> db.column_table_name(p, i)),
                    type == 4 ? List.of("blob") : List.of(), names[i], -1, 0);
        }
        int before = connection.statusBefore();
        try {
            // A server-side prepare describes table fields without running the query again. Expressions with
            // placeholders get their final type from the executed result's JDBC metadata.
            if (mysqlColumns == null) mysqlColumns = connection.describe(jdbcSql);
            if (i < mysqlColumns.length && !mysqlColumns[i].getTableAlias().isEmpty()) {
                org.mariadb.jdbc.client.Column field = mysqlColumns[i];
                String nativeType = switch (field.getType()) {
                    case OLDDECIMAL -> "DECIMAL"; case DECIMAL -> "NEWDECIMAL"; case TINYINT -> "TINY";
                    case SMALLINT -> "SHORT"; case INTEGER -> "LONG"; case BIGINT -> "LONGLONG"; case MEDIUMINT -> "INT24";
                    case VARSTRING -> "VAR_STRING"; case TINYBLOB -> "TINY_BLOB"; case MEDIUMBLOB -> "MEDIUM_BLOB";
                    case LONGBLOB -> "LONG_BLOB"; default -> field.getType().name();
                };
                int pdoType = switch (field.getType()) {
                    case BIT, YEAR, TINYINT, SMALLINT, INTEGER, BIGINT, MEDIUMINT -> 1;
                    default -> 2;
                };
                List<String> flags = new ArrayList<>();
                int bits = field.getFlags();
                if ((bits & 1) != 0) flags.add("not_null");
                if ((bits & 2) != 0) flags.add("primary_key");
                if ((bits & 8) != 0) flags.add("multiple_key");
                if ((bits & 4) != 0) flags.add("unique_key");
                if ((bits & 16) != 0) flags.add("blob");
                return new Column(nativeType, pdoType, null, field.getTableAlias(), flags, names[i],
                        field.getColumnLength(), field.getDecimals());
            }
            ResultSetMetaData m = rows != null ? rows.getMetaData() : statement.getMetaData();
            int col = i + 1;
            String type = m.getColumnTypeName(col);
            return new Column(type, switch (m.getColumnType(col)) {
                case Types.INTEGER, Types.SMALLINT, Types.TINYINT, Types.BIGINT -> 1;
                default -> 2;
            }, null, m.getTableName(col), List.of(), names[i], m.getColumnDisplaySize(col), m.getScale(col));
        } catch (SQLException ex) {
            connection.restoreStatus(before);
            throw ex;
        }
    }

    public void closeCursor() throws SQLException {
        if (connection.sqlite) {
            sqliteRowReady = false;
            sqliteFirstConsumed = false;
            if (sqlitePtr != null && !sqlitePtr.isClosed()) sqlitePtr.safeRunInt(DB::reset);
            return;
        }
        int before = connection.statusBefore();
        try {
            if (rows != null) { rows.close(); rows = null; }
        } catch (SQLException ex) {
            connection.restoreStatus(before);
            throw ex;
        }
    }

    @Override
    public void close() throws SQLException {
        if (connection.sqlite) {
            sqliteRowReady = false;
            sqliteFirstConsumed = false;
            if (sqlitePtr != null && !sqlitePtr.isClosed()) sqlitePtr.close();
            return;
        }
        int before = connection.statusBefore();
        try {
            statement.close();
        } catch (SQLException ex) {
            connection.restoreStatus(before);
            throw ex;
        }
    }
}
