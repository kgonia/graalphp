package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.core.PdoConnection;

import java.sql.SQLException;
import java.util.function.Consumer;

/** InternalIterator's PDO state. getIterator() fetches the first row and subsequent steps share the statement cursor. */
final class B1PdoIterator implements HeldValues, AutoCloseable {
    private final B1InternalObject owner;
    private final B1PdoStatement stmt;
    private Object current;
    private boolean valid;
    private long key;

    private B1PdoIterator(B1InternalObject owner, B1PdoStatement stmt) {
        this.owner = (B1InternalObject) B1Object.retain(owner);
        this.stmt = stmt;
    }

    static B1Object create(B1RequestContext ctx, B1InternalObject owner, B1PdoStatement stmt) throws SQLException {
        B1PdoIterator it = new B1PdoIterator(owner, stmt);
        try {
            it.advance();
            return ctx.allocateInternal("InternalIterator", it);
        } catch (SQLException | RuntimeException | Error ex) { it.close(); throw ex; }
    }

    @Override public void heldValues(Consumer<Object> visit) { visit.accept(owner); visit.accept(current); }
    @Override public void close() {
        B1Thrown.propagate(B1Thrown.released(stmt.ctx, owner, B1Thrown.released(stmt.ctx, current, null)));
    }

    private void advance() throws SQLException {
        Object old = current;
        valid = false;
        current = null;
        B1Object.release(stmt.ctx, old);
        Object[] row = stmt.next();
        if (row != null) {
            current = B1PdoFetch.render(stmt, stmt.mode, row, 0, stmt.modeArgs);
            valid = true;
        }
    }

    Object operation(String method) {
        return switch (method) {
            case "rewind" -> {
                if (key != 0) throw stmt.ctx.error("Error", "Iterator does not support rewinding");
                yield null;
            }
            case "next" -> {
                key++;
                try { advance(); }
                catch (SQLException ex) { stmt.link.failure("PDOStatement::fetch", PdoConnection.Error.from(ex)); }
                yield null;
            }
            case "current" -> B1Object.retain(current);
            case "key" -> key;
            case "valid" -> valid;
            default -> throw new IllegalStateException(method);
        };
    }
}
