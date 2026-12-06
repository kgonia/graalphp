package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.HeldValues;

import java.util.function.Consumer;

/**
 * An instance of an internal class whose state is a builtin's own (a CurlHandle's easy handle, a mysqli link): what
 * php-src keeps in the object's C struct beside its zend_object. The shared core reaches the state through
 * {@link B1CoreHost#internal}; B1 code sees an ordinary object of the class. When the object is freed (its last
 * release, the cycle collector, or the request's shutdown) an {@link AutoCloseable} state is closed, as php-src's
 * free_obj handler frees the native handle; a state that holds PHP values ({@link HeldValues}: callbacks, a
 * CURLOPT_PRIVATE value) shows them to the cycle collector as php-src's get_gc handler does.
 */
public final class B1InternalObject extends B1Object {
    private Object internal;

    B1InternalObject(B1RequestContext ctx, long id, String type, B1RequestContext.ClassDef definition, Object internal) {
        super(ctx, id, type, definition);
        this.internal = internal;
        if (B1Reflection.internalLayout(definition.link().ancestors)) {
            for (String name : definition.props()) {
                B1RequestContext.Property p = definition.properties().get(name);
                if (p == null) p = definition.sites().declarations[slot(name)];
                if (p != null && p.owner() != null && (name.equals("name") || name.equals("class"))
                        && ctx.classDefinition(p.owner()).link().decl == null)
                    reflectedSlot(ctx, name, null).reflectionIdentity(definition.name() + "::$" + name);
            }
        }
        constructing = false;
    }

    /** The builtin's state (null once freed). */
    public Object internal() { return internal; }

    void clearReadonlySource() {
        if (internal instanceof B1DateState ds && ds.readonlySource != null) {
            ds.readonlySource = null;
            unguardReadonlySlots();
        }
    }

    @Override boolean allowDynamicProperties() {
        return !(internal instanceof B1RequestContext.SensitiveValueState)
                && !(internal instanceof B1WeakClasses.WeakMapState)
                && !(internal instanceof B1WeakClasses.WeakRefState);
    }

    /** Attaches the builtin's state during an internal class's constructor. */
    void setInternal(Object internal) { this.internal = internal; }

    @Override Object readAt(B1RequestContext ctx, String name, int symbol) {
        if (internal instanceof B1XmlState.XmlHandle) return B1Array.MISSING;
        return super.readAt(ctx, name, symbol);
    }

    @Override Object quietAt(B1RequestContext ctx, String name, int symbol) {
        if (internal instanceof B1XmlState.XmlHandle) return B1Array.MISSING;
        return super.quietAt(ctx, name, symbol);
    }

    @Override Object readVisible(B1RequestContext ctx, String name) {
        if (internal instanceof B1XmlState.XmlHandle) return B1Array.MISSING;
        return super.readVisible(ctx, name);
    }

    @Override Object readSlow(B1RequestContext ctx, String name, boolean quiet) {
        if (internal instanceof B1SplArrayState) {
            Object value = B1SplProps.read(ctx, this, name, quiet);
            if (value != B1SplProps.SKIP) return value;
        }
        if (internal instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.readProperty(ctx, this, name, quiet);
        }
        if (internal instanceof B1XmlState.XmlHandle) {
            Object val = B1DomProps.readProperty(ctx, this, name);
            if (val != B1Array.MISSING) return val;
        }
        return super.readSlow(ctx, name, quiet);
    }

    @Override boolean hasProperty(B1RequestContext ctx, String name, boolean empty) {
        if (internal instanceof B1SplArrayState) {
            int spl = B1SplProps.has(ctx, this, name, empty);
            if (spl >= 0) return spl == 1;
        }
        if (internal instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.hasProperty(ctx, this, name, empty);
        }
        if (internal instanceof B1XmlState.XmlHandle) {
            int res = B1DomProps.hasProperty(ctx, this, name, empty);
            if (res >= 0) return res == 1;
        }
        return super.hasProperty(ctx, name, empty);
    }

    @Override public void writeAt(B1RequestContext ctx, String name, int symbol, Object value) {
        if (internal instanceof B1SplArrayState && B1SplProps.write(ctx, this, name, value)) return;
        if (internal instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.writeProperty(ctx, this, name, value);
            return;
        }
        if (internal instanceof B1XmlState.XmlHandle && B1DomProps.writeProperty(ctx, this, name, value)) {
            return;
        }
        super.writeAt(ctx, name, symbol, value);
    }

    @Override public void write(B1RequestContext ctx, String name, Object value) {
        if (internal instanceof B1SplArrayState && B1SplProps.write(ctx, this, name, value)) return;
        if (internal instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.writeProperty(ctx, this, name, value);
            return;
        }
        if (internal instanceof B1XmlState.XmlHandle && B1DomProps.writeProperty(ctx, this, name, value)) {
            return;
        }
        super.write(ctx, name, value);
    }

    @Override public void writeNamed(B1RequestContext ctx, Object nameValue, Object value) {
        if (internal instanceof B1XmlState.XmlHandle) {
            String name = nameValue instanceof B1Bytes b ? b.toString() : ctx.string(nameValue);
            write(ctx, name, value);
            return;
        }
        super.writeNamed(ctx, nameValue, value);
    }

    @Override Object writeSlowValue(B1RequestContext ctx, String name, B1Bytes key, Object value) {
        if (internal instanceof B1SplArrayState && B1SplProps.write(ctx, this, name, value)) return value;
        return super.writeSlowValue(ctx, name, key, value);
    }

    @Override public Object writeAtValue(B1RequestContext ctx, String name, int symbol, Object value) {
        if (internal instanceof B1SplArrayState && B1SplProps.write(ctx, this, name, value)) return value;
        return super.writeAtValue(ctx, name, symbol, value);
    }

    @Override void writeSlow(B1RequestContext ctx, String name, B1Bytes key, Object value) {
        if (internal instanceof B1SplArrayState && B1SplProps.write(ctx, this, name, value)) return;
        if (internal instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.writeProperty(ctx, this, name, value);
            return;
        }
        if (internal instanceof B1XmlState.XmlHandle && B1DomProps.writeProperty(ctx, this, name, value)) {
            return;
        }
        super.writeSlow(ctx, name, key, value);
    }

    @Override public void unsetProperty(B1RequestContext ctx, String name) {
        if (internal instanceof B1SplArrayState && B1SplProps.unset(ctx, this, name)) return;
        if (internal instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.unsetProperty(ctx, this, name);
            return;
        }
        super.unsetProperty(ctx, name);
    }

    @Override B1Ref placeOrNull(B1RequestContext ctx, String name, boolean rw) {
        if (internal instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.propertyPlace(ctx, this, name);
        }
        return super.placeOrNull(ctx, name, rw);
    }

    @Override public B1Ref property(B1RequestContext ctx, String name) {
        if (internal instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.propertyPlace(ctx, this, name);
        }
        return super.property(ctx, name);
    }

    @Override public B1Ref propertyAt(B1RequestContext ctx, String name, int symbol) {
        if (internal instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.propertyPlace(ctx, this, name);
        }
        return super.propertyAt(ctx, name, symbol);
    }

    @Override public B1Ref existingProperty(B1RequestContext ctx, String name) {
        if (internal instanceof B1XmlState.SxeHandle) {
            return B1SimpleXmlClasses.propertyPlace(ctx, this, name);
        }
        return super.existingProperty(ctx, name);
    }

    @Override public void writePropertyDim(B1RequestContext ctx, String name, int symbol, Object key, boolean append,
            Object value) {
        if (internal instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.propertyPlace(ctx, this, name).writeElement(ctx, key, append, value);
            return;
        }
        super.writePropertyDim(ctx, name, symbol, key, append, value);
    }

    @Override public void unsetPropertyDim(B1RequestContext ctx, String name, int symbol, Object key) {
        if (internal instanceof B1XmlState.SxeHandle) {
            B1SimpleXmlClasses.propertyPlace(ctx, this, name).unsetElement(ctx, key);
            return;
        }
        super.unsetPropertyDim(ctx, name, symbol, key);
    }

    @Override B1Array publicProperties(B1RequestContext ctx) {
        if (internal instanceof B1XmlState.SxeHandle sxe) {
            return B1SimpleXmlClasses.propertyArray(ctx, sxe);
        }
        return super.publicProperties(ctx);
    }

    /**
     * free_obj: closes the state once. Releasing the PHP values it holds can run a destructor, whose throw goes on
     * chained onto the pending one; any other close failure is the handle's own (php-src's free handlers never
     * throw). Returns the throw to raise.
     */
    Throwable freeInternal(B1RequestContext ctx, Throwable pending) {
        Object state = internal;
        internal = null;
        if (state instanceof AutoCloseable closeable) {
            try { closeable.close(); }
            catch (RuntimeException | Error ex) { pending = B1Thrown.chain(ctx, ex, pending); }
            catch (Exception ignored) { }
        }
        return pending;
    }

    /** The state goes first, then the properties: php-src's free_obj handlers end in zend_object_std_dtor. */
    @Override void clear(B1RequestContext ctx) {
        Throwable pending = freeInternal(ctx, null);
        try { super.clear(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        B1Thrown.propagate(pending);
    }

    @Override public void gcEdges(Consumer<Object> visit) {
        super.gcEdges(visit);
        if (internal instanceof HeldValues held) held.heldValues(visit);
    }
}
