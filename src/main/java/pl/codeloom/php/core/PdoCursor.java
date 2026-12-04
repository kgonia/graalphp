package pl.codeloom.php.core;

import org.sqlite.core.CoreStatement;
import org.sqlite.core.SafeStmtPtr;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;

/** A reusable prepared statement. Rows are stepped on demand, including SQLite's dynamically typed values. */
public final class PdoCursor implements AutoCloseable {
    private final PdoConnection connection;
    private final PreparedStatement statement;
    public final List<String> parameters;
    private final String jdbcSql;
    private org.mariadb.jdbc.client.ColumnDecoder[] mysqlColumns;
    private ResultSet rows;
    private String[] names = new String[0];
    private boolean[] textColumns = new boolean[0];
    private long affected;

    public PdoCursor(PdoConnection connection, String query, boolean emulate, boolean buffered) throws SQLException {
        this.connection = connection;
        PdoSql parsed = PdoSql.parse(query, !connection.sqlite);
        jdbcSql = connection.sqlite ? query : parsed.jdbc();
        if (connection.sqlite) {
            // sqlite3_bind_parameter_index assigns one slot to all occurrences of the same name.
            List<String> slots = new ArrayList<>();
            for (String name : parsed.parameters()) if (name.isEmpty() || !slots.contains(name)) slots.add(name);
            parameters = List.copyOf(slots);
            statement = connection.prepare(query, false);
        } else {
            parameters = parsed.parameters();
            if (parameters.contains("") && parameters.stream().anyMatch(s -> !s.isEmpty()))
                throw new SQLException("mixed named and positional parameters", "HY093");
            statement = connection.prepare(parsed.jdbc(), emulate);
            if (!buffered) statement.setFetchSize(1);
        }
    }

    public void resetBindings() throws SQLException {
        closeCursor();
        statement.clearParameters();
        if (connection.sqlite) {
            for (int i = 1; i <= parameters.size(); i++) statement.setNull(i, Types.NULL);
        }
    }

    public void bind(Object key, Object value) throws SQLException {
        if (key instanceof Long n && n >= 0 && n < parameters.size()) {
            statement.setObject(n.intValue() + 1, value);
            return;
        }
        boolean found = false;
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).equals(key)) {
                statement.setObject(i + 1, value);
                found = true;
            }
        }
        if (!found) throw new SQLException(connection.sqlite ? "column index out of range" : "parameter was not defined",
                connection.sqlite ? "HY000" : "HY093", connection.sqlite ? 25 : 0);
    }

    public void execute() throws SQLException {
        updateResult(statement.execute());
    }

    public boolean nextRowset() throws SQLException {
        boolean result = statement.getMoreResults();
        if (!result && statement.getUpdateCount() == -1) return false;
        updateResult(result);
        return true;
    }

    private void updateResult(boolean hasRows) throws SQLException {
        mysqlColumns = null;
        rows = null;
        affected = hasRows ? 0 : Math.max(0, statement.getLargeUpdateCount());
        if (!connection.sqlite) connection.generated(statement);
        if (hasRows) {
            rows = statement.getResultSet();
            ResultSetMetaData meta = rows.getMetaData();
            names = new String[meta.getColumnCount()];
            textColumns = new boolean[names.length];
            for (int i = 0; i < names.length; i++) {
                names[i] = meta.getColumnLabel(i + 1);
                if (!connection.sqlite) textColumns[i] = switch (meta.getColumnType(i + 1)) {
                    case Types.DATE, Types.TIME, Types.TIMESTAMP, Types.DECIMAL, Types.NUMERIC -> true;
                    default -> false;
                };
            }
            if (rows instanceof org.mariadb.jdbc.client.result.CompleteResult complete && complete.last()) {
                affected = complete.getRow();
                complete.beforeFirst();
            }
        } else names = new String[0];
    }

    /** SQLite's compiled transaction instructions distinguish a writing CTE or PRAGMA from a read. */
    public boolean sqliteReadOnly() throws SQLException {
        String sql = jdbcSql.stripLeading();
        if (sql.regionMatches(true, 0, "EXPLAIN ", 0, 8)) sql = sql.substring(8).stripLeading();
        if (sql.regionMatches(true, 0, "QUERY PLAN ", 0, 11)) sql = sql.substring(11);
        try (PreparedStatement plan = statement.getConnection().prepareStatement("EXPLAIN " + sql);
             ResultSet ops = plan.executeQuery()) {
            while (ops.next()) {
                String op = ops.getString(2);
                if (op.equals("Transaction") && ops.getInt(4) != 0 || op.equals("Vacuum")
                        || op.equals("JournalMode") && ops.getInt(5) >= 0) return false;
            }
        }
        return true;
    }

    public String[] names() { return names; }
    public long rowCount() { return affected; }

    public Object[] next() throws SQLException {
        if (rows == null || !rows.next()) return null;
        Object[] values = new Object[names.length];
        for (int i = 0; i < values.length; i++) {
            int col = i + 1;
            Object value = textColumns[i] ? rows.getString(col) : rows.getObject(col);
            values[i] = switch (value) {
                case Byte n -> n.longValue();
                case Short n -> n.longValue();
                case Integer n -> n.longValue();
                case Float n -> n.doubleValue();
                case Boolean b -> b ? 1L : 0L;
                case java.math.BigInteger n -> n.bitLength() < 64 ? n.longValue() : n.toString();
                case null, default -> value;
            };
        }
        return values;
    }

    public record Column(String nativeType, int paramType, String declared, String table, List<String> flags,
                         String name, long length, long precision) {}
    public Column metadata(int i) throws SQLException {
        if (i < 0 || i >= names.length) return null;
        if (statement instanceof CoreStatement sqlite) {
            SafeStmtPtr ptr = sqlite.pointer;
            int type = ptr.safeRunInt((db, p) -> db.column_type(p, i));
            String nativeType = switch (type) { case 1 -> "integer"; case 2 -> "double"; case 3 -> "string";
                case 4 -> "string"; default -> "null"; };
            return new Column(nativeType, type == 1 ? 1 : type == 5 ? 0 : 2,
                    ptr.safeRun((db, p) -> db.column_decltype(p, i)), ptr.safeRun((db, p) -> db.column_table_name(p, i)),
                    type == 4 ? List.of("blob") : List.of(), names[i], -1, 0);
        }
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
        ResultSetMetaData m = statement.getMetaData();
        int col = i + 1;
        String type = m.getColumnTypeName(col);
        return new Column(type, switch (m.getColumnType(col)) {
            case Types.INTEGER, Types.SMALLINT, Types.TINYINT, Types.BIGINT -> 1;
            default -> 2;
        }, null, m.getTableName(col), List.of(), names[i], m.getColumnDisplaySize(col), m.getScale(col));
    }

    public void closeCursor() throws SQLException {
        if (rows != null) { rows.close(); rows = null; }
    }
    @Override public void close() throws SQLException { statement.close(); }
}
