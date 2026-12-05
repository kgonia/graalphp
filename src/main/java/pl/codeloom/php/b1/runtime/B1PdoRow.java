package pl.codeloom.php.b1.runtime;

import java.util.function.Consumer;

/** PDO's read-only, reusable view of the current row. A live PDORow keeps its statement alive. */
final class B1PdoRow extends B1Object {
    private final B1InternalObject owner;
    private final B1PdoStatement stmt;

    B1PdoRow(B1RequestContext ctx, B1InternalObject owner, B1PdoStatement stmt) {
        super(ctx, ctx.acquireObjectId(), "pdorow", ctx.classDefinition("pdorow"));
        this.owner = (B1InternalObject) B1Object.retain(owner);
        this.stmt = stmt;
        constructing = false;
    }

    Object column(String name) {
        if (name.equals("queryString")) return owner.read(name);
        Object[] values = stmt.currentRow;
        if (values == null) return null;
        Object key = B1Array.key(name);
        if (key instanceof Long n) return n >= 0 && n < values.length ? values[n.intValue()] : null;
        for (int i = 0; i < values.length; i++) if (stmt.label(i).equals(name)) return values[i];
        return null;
    }

    @Override Object readAt(B1RequestContext ctx, String name, int symbol) { return column(name); }
    @Override Object quietAt(B1RequestContext ctx, String name, int symbol) { return column(name); }
    @Override Object readSlow(B1RequestContext ctx, String name, boolean quiet) { return column(name); }
    @Override Object readVisible(B1RequestContext ctx, String name) { return column(name); }
    @Override boolean hasProperty(B1RequestContext ctx, String name, boolean empty) {
        Object value = column(name);
        return empty ? B1RequestContext.truth(value) : value != null;
    }
    @Override void writeSlow(B1RequestContext ctx, String name, B1Bytes key, Object value) {
        throw ctx.error("Error", "Cannot write to PDORow property");
    }
    @Override public void unsetProperty(B1RequestContext ctx, String name) {
        throw ctx.error("Error", "Cannot unset PDORow property");
    }
    @Override B1Ref placeOrNull(B1RequestContext ctx, String name, boolean rw) {
        throw ctx.error("Error", "Cannot write to PDORow property");
    }

    @Override public void gcEdges(Consumer<Object> visit) { visit.accept(owner); }
    @Override void clear(B1RequestContext ctx) {
        stmt.lazyRow = null;
        super.clear(ctx);
        B1Object.release(ctx, owner);
    }
}
