package pl.codeloom.php.b1.runtime;

/** A CV, alias, or property. Aliases share the slot's one count on its contents. */
public final class B1Ref extends B1Counted implements B1GcNode {
    protected Object value;
    public final Object get() { return value; }
    private void replace(B1RequestContext context, Object next) {
        Object old = value;
        B1Object.retain(next);
        value = next;
        B1Object.release(context, old);
    }
    private boolean defined, reference;
    boolean defined() { return defined; }
    /** Takes ownership of a value without counting it again (boxing a fast CV). */
    void adopt(Object owned) { value = owned; defined = true; unset = false; }
    boolean reference() { return reference; }
    public B1Ref asReference(B1RequestContext ctx) { markReference(ctx); return this; }
    void markReference(B1RequestContext ctx) {
        requireReferenceable(ctx);
        reference = true;
        defined = true;
    }
    /** FETCH_OBJ_W with ZEND_FETCH_REF: an uninitialized non-nullable typed property cannot be referenced. */
    void requireReferenceable(B1RequestContext ctx) {
        if (!defined && typed() && !nullable()) throw ctx.error("Error",
                "Cannot access uninitialized non-nullable property " + decl.property + " by reference");
    }
    private boolean nullable() { return decl.type.equals("mixed") || decl.type.startsWith("?"); }
    private int bindings = 1;

    /**
     * A declared property as its slot checks it: the type, the name errors print (Class::$name), the folded scope
     * the type resolves self in, the root scope a readonly write is checked from, readonly, and the set visibility.
     * Immutable, so the slots of every instance of a class share one per declared slot ({@link
     * B1RequestContext.MethodSites#refDecl}).
     */
    static final class Decl {
        final String type, property, scope, rootScope;
        final boolean readonly;
        final int setVisibility;
        Decl(String type, String property, String scope, String rootScope, boolean readonly, int setVisibility) {
            this.type = type;
            this.property = property;
            this.scope = scope;
            this.rootScope = rootScope;
            this.readonly = readonly;
            this.setVisibility = setVisibility;
        }
        /** The declaration of owner::$name (owner as declared, root the folded class a readonly write is checked from). */
        static Decl of(String owner, String name, String root, B1RequestContext.Property declaration) {
            String scope = declaration.owner() != null ? declaration.owner() : pl.codeloom.php.ir.AsciiCase.lower(owner);
            return new Decl(declaration.type(), printed(owner) + "::$" + name, scope, root != null ? root : scope,
                    declaration.isReadonly(), declaration.access() == null ? 0 : declaration.access().setVisibility());
        }
    }
    /** The declaration this slot holds a property of; null for a CV, an element, or a dynamic property. */
    private Decl decl;
    private boolean reinitable;
    private String reflectionIdentity;
    private static String printed(String name) {
        int nul = name.indexOf('\0');
        return nul >= 0 ? name.substring(0, nul) : name;
    }
    void declare(B1RequestContext ctx, String owner, String name, B1RequestContext.Property declaration) {
        declare(ctx, Decl.of(owner, name, null, declaration), declaration);
    }
    /** A declared property's slot: its declaration, then its default unless already defined. */
    void declare(B1RequestContext ctx, Decl d, B1RequestContext.Property declaration) {
        decl = d;
        if (!defined && declaration.initialized()) setProperty(ctx, ctx.classRuntime.propertyDefault(declaration.initial()));
    }
    /** An inline typed property's slot boxed into this binding (B1Object.box): its declaration, its value as it is. */
    void typedAs(Decl d) { decl = d; }
    /** The declaration's type, name and declaring class scope, the default left for later. */
    void declareType(String owner, String name, B1RequestContext.Property declaration) {
        declareType(owner, name, null, declaration);
    }
    void declareType(String owner, String name, String root, B1RequestContext.Property declaration) {
        decl = Decl.of(owner, name, root, declaration);
    }
    void reflectionIdentity(String name) { reflectionIdentity = name; }
    boolean readonly() { return decl != null && decl.readonly; }
    boolean reinitable() { return reinitable; }
    String propertyName() { return decl == null ? null : decl.property; }
    void setReinitable(boolean on) {
        if (on) {
            if (readonly() && defined) reinitable = true;
        } else {
            reinitable = false;
        }
    }
    void checkReadonlyScope(B1RequestContext ctx, String operation) {
        int visibility = decl.setVisibility == 0 ? 2 : decl.setVisibility;
        if (!ctx.classRuntime.visibleFrom(visibility, decl.rootScope, ctx.scope())) {
            throw ctx.error("Error", "Cannot " + operation + (visibility == 4 ? " private" : " protected") + "(set) readonly property "
                    + decl.property + " from " + ctx.scopeName());
        }
    }
    public Object readProperty(B1RequestContext ctx) {
        if (!defined && typed()) throw ctx.error("Error","Typed property " + decl.property + " must not be accessed before initialization");
        return get();
    }
    public void set(B1RequestContext ctx, Object next) {
        assign(ctx,next,true);
    }
    public void setProperty(B1RequestContext ctx, Object next) {
        assign(ctx,next,false);
    }
    public Object setValue(B1RequestContext ctx, Object next) {
        return assign(ctx,next,true);
    }
    public Object setPropertyValue(B1RequestContext ctx, Object next) {
        return assign(ctx,next,false);
    }
    /** Writes through a CV alias binding and returns an owned (retained) copy of the stored/coerced value. */
    public Object setOwned(B1RequestContext ctx, Object next) {
        Decl d = decl;
        if (d != null && d.readonly) {
            if (defined && !reinitable)
                throw ctx.error("Error", "Cannot modify readonly property " + d.property);
            checkReadonlyScope(ctx, "modify");
        }
        if (d != null && d.type != null && !d.type.equals("mixed") && !(next == null && nullable())) {
            Object coerced = B1Types.accept(ctx, next, d.type, ctx.strict(), d.scope);
            if (coerced == B1Types.REJECT) {
                ctx.finishDiagnostic();
                throw ctx.error("TypeError", "Cannot assign " + ctx.typeName(next)
                        + " to reference held by property " + d.property + " of type "
                        + B1Types.display(ctx, d.type, d.scope));
            }
            next = coerced;
        }
        defined = true;
        unset = false;
        reinitable = false;
        B1Object.retain(next);
        try {
            replace(ctx, next);
        } catch (Throwable ex) {
            Throwable pending = ex;
            try { B1Object.release(ctx, next); } catch (Throwable more) { pending = B1Thrown.chain(ctx, more, pending); }
            B1Thrown.propagate(pending);
        }
        return next;
    }
    /** unserialize() fills a declared typed/readonly property directly, bypassing scope and readonly reinit guards. */
    void setSerializedProperty(B1RequestContext ctx, Object next) {
        defined = true;
        unset = false;
        reinitable = false;
        replace(ctx, next);
    }
    void setReflected(B1RequestContext ctx, Object next) {
        assign(ctx, next, false, true);
    }
    private Object assign(B1RequestContext ctx, Object next, boolean throughReference) {
        return assign(ctx, next, throughReference, false);
    }
    private Object assign(B1RequestContext ctx, Object next, boolean throughReference, boolean reflection) {
        if (reflectionIdentity != null && !throughReference)
            throw ctx.error("ReflectionException", "Cannot set read-only property " + reflectionIdentity);
        Decl d = decl;
        if (d != null && d.readonly) {
            if (defined && !reinitable)
                throw ctx.error("Error", "Cannot modify readonly property " + d.property);
            if (!reflection) checkReadonlyScope(ctx, "modify");
        }
        if (d != null && d.type != null && !d.type.equals("mixed") && !(next == null && nullable())) {
            Object coerced = B1Types.accept(ctx,next,d.type,!reflection && ctx.strict(),d.scope);
            if (coerced == B1Types.REJECT) {
                ctx.finishDiagnostic();
                throw ctx.error("TypeError","Cannot assign " + ctx.typeName(next)
                    + (throughReference ? " to reference held by property " : " to property ") + d.property + " of type "
                    + B1Types.display(ctx,d.type,d.scope));
            }
            next = coerced;
        }
        defined = true;
        unset = false;
        reinitable = false;
        replace(ctx, next);
        return next;
    }
    void detachProperty() { decl = null; reflectionIdentity = null; reinitable = false; }
    void guardTemporaryReadonly(String source) {
        Decl d = decl;
        decl = d == null ? new Decl(null, source, null, null, true, 0)
                : new Decl(d.type, source, d.scope, d.rootScope, true, d.setVisibility);
        reinitable = false;
    }
    /** unset() cleared this property slot (php-src's IS_PROP_UNINIT is gone): __get and __set now apply to it. */
    private boolean unset;
    boolean wasUnset() { return unset; }
    boolean typed() { return decl != null && decl.type != null; }
    /** An undefined typed property never unset (IS_PROP_UNINIT): reads error, writes and isset bypass magic. */
    boolean uninitialized() { return !defined && !unset; }
    void markUnset() { unset = true; }
    /** The slot unset() leaves for a property: undefined, of the same declaration, marked unset. */
    B1Ref emptied() {
        B1Ref slot = new B1Ref();
        slot.decl = decl;
        slot.reflectionIdentity = reflectionIdentity;
        slot.unset = true;
        return slot;
    }
    void clear(B1RequestContext ctx) { defined = false; replace(ctx,null); }
    public void unsetElement(B1RequestContext ctx,Object key) {
        Object base = get();
        if (base instanceof B1Array array) {
            Object canonical = ctx.arrayKey(key);
            if (array.contains(canonical)) writable(ctx).remove(ctx,canonical);
        } else if (base instanceof B1Bytes || base instanceof String)
            throw ctx.error("Error","Cannot unset string offsets");
        else if (base instanceof B1Object || base instanceof B1Closure) ctx.offsetUnset(base,key);
    }
    public Object increment(B1RequestContext ctx,boolean up,boolean prefix) {
        Object old = readProperty(ctx);
        if (readonly()) {
            if (defined && !reinitable)
                throw ctx.error("Error", "Cannot modify readonly property " + decl.property);
            checkReadonlyScope(ctx, "modify");
        }
        Object value = ctx.add(old,up ? 1L : -1L);
        set(ctx,value);
        return prefix ? value : old;
    }
    B1Array writable(B1RequestContext ctx) {
        Object old = get();
        B1Array array = ctx.writableArray(old);
        if (array != old) {
            try { set(ctx,array); } finally { array.release(ctx); }
        }
        return array;
    }
    /** FETCH_DIM_RW of a compound assignment: an undefined key warns, then holds null. */
    public B1Ref childRW(B1RequestContext ctx,Object key) {
        if (get() instanceof B1Object || get() instanceof B1Closure) return ctx.offsetPlace(get(),key,true);
        if (get() instanceof B1Bytes || get() instanceof String) throw ctx.error("Error","Cannot use assign-op operators with string offsets");
        B1Array array = writable(ctx);
        Object canonical = ctx.arrayKey(key);
        if (!array.contains(canonical)) ctx.diagnostic("Warning","Undefined array key " + B1RequestContext.describeKey(canonical));
        return array.reference(ctx,canonical);
    }
    /** ZEND_ASSIGN_DIM_OP on this container's element key. The result is borrowed. */
    public Object compoundElement(B1RequestContext ctx,Object key,int opcode,Object value) {
        if (get() instanceof B1Object || get() instanceof B1Closure) return ctx.offsetCompound(get(),key,opcode,value);
        return childRW(ctx,key).compound(ctx,opcode,value);
    }
    /** ZEND_ASSIGN_*_OP on this place. The result is a scalar or string owned by the place. */
    public Object compound(B1RequestContext ctx,int opcode,Object value) {
        Object result = ctx.keep(ctx.arithmetic(opcode,readProperty(ctx),value));
        set(ctx,result);
        return result;
    }
    /** FETCH_DIM_UNSET: a missing container ends the path without creating anything. */
    public static B1Ref unsetChild(B1Ref ref,B1RequestContext ctx,Object key) {
        if (ref == null) return null;
        Object base = ref.get();
        if (base instanceof B1Array array) {
            Object canonical = ctx.arrayKey(key);
            return array.contains(canonical) ? ref.writable(ctx).reference(ctx,canonical) : null;
        }
        if (base instanceof B1Bytes || base instanceof String) throw ctx.error("Error","Cannot unset string offsets");
        if (base instanceof B1InternalObject in && in.internal() instanceof B1SplArrayState) return B1SplArrays.unsetChildPlace(ctx,in,key);
        if (base instanceof B1Object || base instanceof B1Closure) return ctx.offsetUnsetPlace(base,key);
        return null;
    }
    public static void unsetElementOf(B1Ref ref,B1RequestContext ctx,Object key) {
        if (ref != null) ref.unsetElement(ctx,key);
    }
    /** FETCH_DIM_W of a place that becomes a reference (foreach by reference, an array literal's &$a[k]). */
    public B1Ref childRef(B1RequestContext ctx,Object key) {
        if (get() instanceof B1Bytes || get() instanceof String) throw ctx.error("Error","Cannot create references to/from string offsets");
        return child(ctx,key,false);
    }
    /** Binds an array element to an existing reference (ZEND_ASSIGN_REF to AST_DIM). */
    public void bindElement(B1RequestContext ctx, Object key, boolean append, B1Ref ref) {
        if (!append && (get() instanceof B1Bytes || get() instanceof String))
            throw ctx.error("Error", "Cannot create references to/from string offsets");
        if (get() instanceof B1Object || get() instanceof B1Closure) {
            if (B1WeakClasses.isMap(get())) { B1WeakClasses.bindElement(ctx, (B1InternalObject) get(), key, append, ref); return; }
            ctx.diagnostic("Notice", "Indirect modification of overloaded element of " + ctx.typeName(get()) + " has no effect");
            return;
        }
        B1Array array = writable(ctx);
        Object canonical = append ? array.appendKey(ctx) : ctx.arrayKey(key);
        array.putInit(ctx, canonical, ref);
    }
    public B1Ref child(B1RequestContext ctx,Object key,boolean append) {
        if (get() instanceof B1Object || get() instanceof B1Closure) return append ? ctx.offsetAppendPlace(get()) : ctx.offsetPlace(get(),key);
        if (!append && (get() instanceof B1Bytes || get() instanceof String)) throw ctx.error("Error","Cannot use string offset as an array");
        B1Array array = writable(ctx);
        return array.reference(ctx,append ? array.appendKey(ctx) : ctx.arrayKey(key));
    }
    /** Fast ++$ref[$key] / --$ref[$key] without boxing the element slot into a persistent B1Ref. */
    public Object incrementElement(B1RequestContext ctx, Object key, boolean up, boolean prefix) {
        if (value instanceof B1Array a && a.unique()) {
            Object r = a.incrementInPlace(ctx, key, up, prefix);
            if (r != B1Array.MISSING) return r;
        }
        if (value instanceof B1InternalObject in && B1SplArrays.hasNativeOffsetGet(ctx, in)) {
            return B1SplArrays.dimPlace(ctx, in, key, true).increment(ctx, up, prefix);
        }
        return child(ctx, key, false).increment(ctx, up, prefix);
    }
    public Object writeElementValue(B1RequestContext ctx, Object key, boolean append, Object val) {
        if (value instanceof B1Array a && a.unique()) {
            if (append) { a.append(ctx, val); return val; }
            return a.putValue(ctx, key, val);
        }
        Object base = value;
        if (base instanceof B1Array array) {
            if (!append && array.sameAt(key, val)) return val;
            B1Array w = writable(ctx);
            if (append) { w.append(ctx, val); return val; }
            return w.putValue(ctx, key, val);
        }
        if (!append && (base instanceof B1Bytes || base instanceof String)) {
            byte[] bytes = B1Bytes.bytes(base);
            Long offset = ctx.stringOffset(key,false);
            if (offset == null) throw ctx.error("TypeError","Cannot access offset of type " + ctx.typeName(key) + " on string");
            long index = offset < 0 ? offset + bytes.length : offset;
            if (index < 0) { ctx.diagnostic("Warning","Illegal string offset " + offset); return null; }
            byte[] source = ctx.stringBytes(val);
            if (source.length == 0) throw ctx.error("Error","Cannot assign an empty string to a string offset");
            if (source.length > 1) ctx.diagnostic("Warning","Only the first byte will be assigned to the string offset");
            byte[] result = java.util.Arrays.copyOf(bytes,Math.max(bytes.length,Math.toIntExact(index + 1)));
            if (index > bytes.length) java.util.Arrays.fill(result,bytes.length,(int)index,(byte)' ');
            result[(int)index] = source[0];
            set(ctx,B1Bytes.of(result));
            return B1Bytes.of(new byte[]{source[0]});
        }
        if (base instanceof B1Object || base instanceof B1Closure) { ctx.offsetSet(base,key,append,val); return val; }
        B1Array array = writable(ctx);
        if (append) { array.append(ctx, val); return val; }
        return array.putValue(ctx, key, val);
    }
    public void writeElement(B1RequestContext ctx, Object key, boolean append, Object val) {
        if (value instanceof B1Array a && a.unique()) {
            if (append) a.append(ctx, val); else a.put(ctx, key, val);
            return;
        }
        writeElementRest(ctx, key, append, val);
    }
    private void writeElementRest(B1RequestContext ctx, Object key, boolean append, Object val) {
        Object base = value;
        if (base instanceof B1Array array) {
            if (!append && array.sameAt(key, val)) return;
            B1Array w = writable(ctx);
            if (append) w.append(ctx, val); else w.put(ctx, key, val);
            return;
        }
        writeElementSlow(ctx, base, key, append, val);
    }
    private void writeElementSlow(B1RequestContext ctx, Object base, Object key, boolean append, Object value) {
        if (!append && (base instanceof B1Bytes || base instanceof String)) {
            byte[] bytes = B1Bytes.bytes(base);
            Long offset = ctx.stringOffset(key,false);
            if (offset == null) throw ctx.error("TypeError","Cannot access offset of type " + ctx.typeName(key) + " on string");
            long index = offset < 0 ? offset + bytes.length : offset;
            if (index < 0) { ctx.diagnostic("Warning","Illegal string offset " + offset); return; }
            byte[] source = ctx.stringBytes(value);
            if (source.length == 0) throw ctx.error("Error","Cannot assign an empty string to a string offset");
            if (source.length > 1) ctx.diagnostic("Warning","Only the first byte will be assigned to the string offset");
            byte[] result = java.util.Arrays.copyOf(bytes,Math.max(bytes.length,Math.toIntExact(index + 1)));
            if (index > bytes.length) java.util.Arrays.fill(result,bytes.length,(int)index,(byte)' ');
            result[(int)index] = source[0];
            set(ctx,B1Bytes.of(result)); return;
        }
        if (base instanceof B1Object || base instanceof B1Closure) { ctx.offsetSet(base,key,append,value); return; }
        B1Array array = writable(ctx);
        if (append) array.append(ctx,value); else array.put(ctx,key,value);
    }
    Decl decl() { return decl; }
    String reflectionIdentity() { return reflectionIdentity; }
    void releaseBootstrapAlloc() { --bindings; }
    public int gcCount() { return bindings; }
    boolean shared() { return bindings > 1; }
    void bind() { bindings++; }
    void unbind(B1RequestContext ctx) {
        int remaining = --bindings;
        if (remaining == 0 || gcState >= 0) unbindSlow(ctx, remaining);
    }
    private void unbindSlow(B1RequestContext ctx, int remaining) {
        if ((gcState < 0) != (remaining > 0)) ctx.cycles.dropped(ctx,this,remaining);
        if (remaining == 0) clear(ctx);
    }
}
