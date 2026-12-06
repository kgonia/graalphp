package pl.codeloom.php.b1.runtime;

import java.util.List;

/** A request-local instance. The registry tracks destructors independently of the JVM garbage collector.
 * Declared properties live in a flat slot array laid out by the class; dynamic ones follow in creation order. A
 * slot holds its value directly, or a B1Ref once it is readonly, hooked, unset, or fetched as a place (a
 * reference). A typed one (MethodSites#inlineTyped) holds its value too, or {@link #UNINIT} before its first
 * write: its writes check the layout's type, and a B1Ref boxing it takes its declaration. */
public non-sealed class B1Object extends B1Counted implements B1GcNode {
    private static final Object[] NO_SLOTS = {};
    /** An inline typed slot never written yet (php-src's IS_UNDEF with IS_PROP_UNINIT): no value, no edge. */
    static final Object UNINIT = new Object();
    /** Ensure PhpResource is loaded before C2 compiles retain/release instanceof checks. */
    private static final Class<?> RESOURCE_CLASS = pl.codeloom.php.core.PhpResource.class;
    final long id;
    final String type;
    private final B1RequestContext.ClassDef definition;
    private final B1RequestContext.MethodSites layout;
    private final Object[] slots;
    private String[] dynNames;
    private B1Bytes[] dynKeys;
    private Object[] dynValues;
    private int dynCount;
    private java.util.HashMap<String,Integer> dynIndex;
    /** Frozen cache of get_object_vars() for unmodified dynamic-only scalar objects (e.g. stdClass rows). */
    private B1Array cachedVars;
    private int count = 1; // NEW owns its result
    /**
     * Running builtins whose callback resolved to this object (zend_fcall_info_cache's uncounted object): see
     * {@link #pin}.
     */
    private int pins;
    private boolean destructed;
    private boolean hasCounted;
    boolean constructing = true;

    private static boolean counted(Object v) {
        return v != null && !(v instanceof B1Bytes) && !(v instanceof Long)
                && (v instanceof B1Counted || v instanceof pl.codeloom.php.core.PhpResource);
    }

    B1Object(B1RequestContext ctx,long id, String type, B1RequestContext.ClassDef definition) {
        this.id = id;
        this.type = type;
        this.definition = definition;
        layout = definition.sites();
        int n = layout.names.length;
        Object[] plain = layout.plainDefaults;
        if (plain != null) {
            slots = n == 0 ? NO_SLOTS : plain.clone();
            if (getClass() != B1Object.class) hasCounted = true;
            return;
        }
        boolean held = getClass() != B1Object.class;
        slots = new Object[n];
        for (int i = 0; i < n; i++) {
            B1RequestContext.Property prop = layout.declarations[i];
            if (prop != null && prop.type() == null && prop.initialized()) {
                Object v = retain(ctx.classRuntime.propertyDefault(prop.initial()));
                slots[i] = v;
                if (counted(v)) held = true;
            } else if (prop == null) slots[i] = null; // an internal class's property: null until its builtin writes it
            else if (layout.inlineTyped[i] && !prop.initialized()) slots[i] = UNINIT;
            else if (layout.inlineTyped[i] && inlineDefault(ctx, i, prop)) {
                if (counted(slots[i])) held = true;
            } else {
                B1Ref slot = new B1Ref();
                slot.declare(ctx, decl(i), prop);
                slots[i] = slot;
                held = true;
            }
        }
        hasCounted = held;
    }
    /** An inline typed slot's default as its type takes it (B1Ref#assign's check), stored; false when the type
     * rejects it (the B1Ref path then raises B1Ref's error). */
    private boolean inlineDefault(B1RequestContext ctx, int i, B1RequestContext.Property prop) {
        Object v = ctx.classRuntime.propertyDefault(prop.initial());
        Object coerced = typedOrReject(ctx, i, v);
        if (coerced == B1Types.REJECT) return false;
        slots[i] = retain(coerced);
        return true;
    }
    /** Slot i's declaration as a B1Ref checks it (one per class and slot, MethodSites#refDecl). */
    private B1Ref.Decl decl(int i) {
        B1Ref.Decl decl = layout.refDecl(i, definition);
        if (decl == null) decl = layout.keepRefDecl(i, definition, B1Ref.Decl.of(ownerName(i), layout.names[i], root(i),
                layout.declarations[i]));
        return decl;
    }
    /** next as inline typed slot i's type takes it in the running code's mode (B1Ref#assign's check), or REJECT. */
    private Object typedOrReject(B1RequestContext ctx, int i, Object next) {
        if (B1RequestContext.MethodSites.fastAccepts(layout.typeKind[i], next)) return next;
        String type = layout.declarations[i].type();
        if (type.equals("mixed") || next == null && type.startsWith("?")) return next;
        return B1Types.accept(ctx, next, type, ctx.strict(), decl(i).scope);
    }
    /** next as inline typed slot i's type takes it, or B1Ref#assign's TypeError. */
    private Object typed(B1RequestContext ctx, int i, Object next) {
        Object coerced = typedOrReject(ctx, i, next);
        if (coerced != B1Types.REJECT) return coerced;
        B1Ref.Decl d = decl(i);
        ctx.finishDiagnostic();
        throw ctx.error("TypeError", "Cannot assign " + ctx.typeName(next) + " to property " + d.property + " of type "
                + B1Types.display(ctx, d.type, d.scope));
    }

    B1RequestContext.ClassDef definition() { return definition; }
    @HotPath(lookup = true)
    B1Callable method(B1RequestContext ctx, String folded) { return definition.methods().get(folded); }

    private static Object value(Object slot) { return slot instanceof B1Ref ref ? ref.get() : slot == UNINIT ? null : slot; }
    private static boolean defined(Object slot) { return slot instanceof B1Ref ref ? ref.defined() : slot != UNINIT; }
    /** The declared slot of a property name, or -1. */
    int slot(String name) {
        Integer i = layout.index.get(name);
        return i == null ? -1 : i;
    }
    private int dynamic(String name) {
        if (dynCount == 0) return -1;
        if (dynIndex != null) {
            Integer i = dynIndex.get(name);
            return i == null ? -1 : i;
        }
        for (int i = 0; i < dynCount; i++) if (dynNames[i].equals(name)) return i;
        return -1;
    }
    private int addDynamic(String name, B1Bytes key, Object value) {
        cachedVars = null;
        if (dynNames == null) {
            dynNames = new String[4]; dynKeys = new B1Bytes[4]; dynValues = new Object[4];
        } else if (dynCount == dynNames.length) {
            int capacity = dynCount * 2;
            dynNames = java.util.Arrays.copyOf(dynNames, capacity);
            dynKeys = java.util.Arrays.copyOf(dynKeys, capacity);
            dynValues = java.util.Arrays.copyOf(dynValues, capacity);
        }
        int i = dynCount++;
        dynNames[i] = name; dynKeys[i] = key; dynValues[i] = value;
        if (counted(value)) hasCounted = true;
        if (dynIndex != null) dynIndex.put(name, i);
        else if (dynCount > 8) {
            dynIndex = new java.util.HashMap<>();
            for (int j = 0; j < dynCount; j++) dynIndex.put(dynNames[j], j);
        }
        return i;
    }
    private B1Bytes dynamicKey(int i) {
        B1Bytes key = dynKeys[i];
        if (key == null) dynKeys[i] = key = B1Bytes.ofUtf8(dynNames[i]);
        return key;
    }
    /** The name of slot i reaches slot i from the current scope (a public one always does). */
    private boolean visible(B1RequestContext ctx, int slot) {
        if (layout.access[slot] == 1) return true;
        // a hooked or asymmetric property takes the slow paths, which run its hooks and check its set visibility
        if ((layout.access[slot] & B1RequestContext.MethodSites.SPECIAL) != 0) return false;
        String owner = layout.owners[slot];
        String scope = ctx.scope();
        String effective = owner == null ? type : owner;
        if (effective == scope || effective.equals(scope)) return true;
        return reach(ctx, slot, layout.names[slot], true) == slot;
    }

    // ---- zend_get_property_offset and the magic handlers (zend_std_read/write/has/unset_property) ----

    /** Offsets besides slots: an undeclared (or another class's private) property, an inaccessible one. */
    static final int DYNAMIC = -1, WRONG = -2;
    private static final int IN_GET = 1, IN_SET = 2, IN_UNSET = 4, IN_ISSET = 8;
    /** Per property name, the magic handlers running for it on this object (zend_get_property_guard). */
    private java.util.HashMap<String,Integer> guards;

    private String owner(int i) { String o = layout.owners[i]; return o == null ? type : o; }
    private String ownerName(int i) { String o = layout.ownerNames[i]; return o == null ? definition.name() : o; }
    private String root(int i) { String r = layout.roots[i]; return r == null ? owner(i) : r; }

    /** zend_get_property_offset: the slot name reaches from the current scope, DYNAMIC, or WRONG (silent: no
     * error raised for an inaccessible one). */
    int offset(B1RequestContext ctx, String name, boolean silent) {
        int i = slot(name);
        if (i < 0) {
            if (!name.isEmpty() && name.charAt(0) == '\0') {
                if (!silent) throw ctx.error("Error", "Cannot access property starting with \"\\0\"");
                return WRONG;
            }
            return DYNAMIC;
        }
        return layout.access[i] == 1 ? i : reach(ctx, i, name, silent);
    }
    private int reach(B1RequestContext ctx, int i, String name, boolean silent) {
        int access = layout.access[i] & ~B1RequestContext.MethodSites.SPECIAL;
        if (access == 1) return i;
        String scope = ctx.scope(), owner = owner(i);
        if (owner.equals(scope)) return i;
        if ((access & 8) != 0) {
            // ZEND_ACC_CHANGED: the scope's own private property of that name, which this class redeclared
            if (scope != null && !scope.equals(type))
                for (int j = 0; j < layout.names.length; j++)
                    if (layout.visibility[j] == 4 && layout.names[j].equals(name) && owner(j).equals(scope)) return j;
            if ((access & 7) == 1) return i;
        }
        if ((access & 7) == 4) {
            if (!owner.equals(type)) return DYNAMIC; // a parent's private property: not this scope's
        } else if (scope != null && ctx.classRuntime.visibleFrom(2, root(i), scope)) return i;
        if (!silent) throw badAccess(ctx, i, name);
        return WRONG;
    }
    private static String printed(String name) {
        int nul = name.indexOf('\0');
        return nul >= 0 ? name.substring(0, nul) : name;
    }
    private B1Thrown badAccess(B1RequestContext ctx, int i, String name) {
        return ctx.error("Error", "Cannot access " + ((layout.access[i] & 7) == 2 ? "protected" : "private")
                + " property " + printed(definition.name()) + "::$" + name);
    }
    private int magic() { return definition.link().magic; }
    private boolean guarded(String name, int kind) {
        Integer g = guards == null ? null : guards.get(name);
        return g != null && (g & kind) != 0;
    }
    private void guard(String name, int kind, boolean on) {
        if (guards == null) guards = new java.util.HashMap<>();
        int g = guards.getOrDefault(name, 0);
        g = on ? g | kind : g & ~kind;
        if (g == 0) guards.remove(name); else guards.put(name, g);
    }
    /** Calls a magic handler for name under its guard, the object held for the call. Returns the owned result. */
    private Object callMagic(B1RequestContext ctx, String handler, int kind, String name, Object value, boolean withValue) {
        B1Callable fn = method(ctx, handler);
        B1Bytes key = B1Bytes.ofUtf8(name);
        count++;
        guard(name, kind, true);
        Throwable pending = null;
        Object result = null;
        try { result = withValue ? fn.invoke2(ctx, this, key, value) : fn.invoke1(ctx, this, key); }
        catch (Throwable ex) { pending = ex; }
        guard(name, kind, false);
        try { drop(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        if (pending != null) {
            try { release(ctx, result); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
            B1Thrown.propagate(pending);
        }
        return result;
    }
    /** A slot holding an uninitialized typed property (one unset() never cleared). */
    private static boolean uninit(Object slot) {
        return slot == UNINIT || slot instanceof B1Ref ref && ref.uninitialized() && ref.typed();
    }
    /** A slot of a typed property: an inline one's sentinel, or a typed B1Ref. */
    private static boolean typedSlot(Object slot) { return slot == UNINIT || slot instanceof B1Ref ref && ref.typed(); }

    private pl.codeloom.php.ir.IrUnit.PropertyAccess access(int slot) {
        if ((layout.access[slot] & B1RequestContext.MethodSites.SPECIAL) == 0) return null;
        B1RequestContext.Property declaration = layout.declarations[slot];
        return declaration == null ? null : declaration.access();
    }

    private boolean inPropertyHook(B1RequestContext ctx, String name) {
        B1Frame frame = ctx.frame();
        if (frame == null || frame.calledThis != this) return false;
        String suffix = "::$" + name + "::";
        return frame.function.endsWith(suffix + "get") || frame.function.endsWith(suffix + "set");
    }

    private Object hookRead(B1RequestContext ctx, int i, String name, boolean quiet) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        if (access == null || inPropertyHook(ctx, name)) return B1Array.MISSING;
        if (access.get()) {
            B1Callable hook = method(ctx, ctx.folded("$" + name + "::get"));
            return ctx.keep(hook.invoke0(ctx, this));
        }
        if (access.virtual()) throw ctx.error("Error", "Property " + typedName(i, name) + " is write-only");
        return B1Array.MISSING;
    }

    private void checkSetVisibility(B1RequestContext ctx, int i, String operation) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        if (access == null || access.setVisibility() <= 1 || ctx.classRuntime.visibleFrom(access.setVisibility(), owner(i), ctx.scope())) return;
        throw ctx.error("Error", "Cannot " + operation + " " + (access.setVisibility() == 4 ? "private" : "protected")
                + "(set) " + (layout.declarations[i].isReadonly() ? "readonly " : "") + "property "
                + typedName(i, layout.names[i]) + " from " + ctx.scopeName());
    }

    /** Whether slot i has a get or set hook that runs here (not inside one of its own hooks on this object). */
    private boolean hookActive(B1RequestContext ctx, int i) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        return access != null && (access.get() || access.set()) && !inPropertyHook(ctx, layout.names[i]);
    }

    /** A place for value that only a held object survives (a temporary), or the error php-src raises instead. */
    private B1Ref indirectPlace(B1RequestContext ctx, Object value, String error) {
        if (value instanceof B1Object || value instanceof B1Closure) {
            B1Ref temp = new B1Ref();
            temp.adopt(retain(value));
            return ctx.keep(temp);
        }
        throw ctx.error("Error", error);
    }

    /** Whether a fetch of slot i for writing must take specialPlace: an active hook, or a set visibility the
     * scope lacks (a readonly property's own checks cover it). */
    private boolean specialFetch(B1RequestContext ctx, int i) {
        if (hookActive(ctx, i)) return true;
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        return access != null && access.setVisibility() > 1 && !layout.declarations[i].isReadonly()
                && !ctx.classRuntime.visibleFrom(access.setVisibility(), owner(i), ctx.scope());
    }

    /**
     * zend_std_get_property_ptr_ptr of a hooked or asymmetric property (slot i, specialFetch): direct (++, op=) on
     * a hooked one gives null, so the caller reads through the get hook and writes through the set hook; an
     * indirect fetch (dim write, reference, by-reference argument) of a hooked one, or of one whose set visibility
     * the scope lacks, reaches only a held object.
     */
    private B1Ref specialPlace(B1RequestContext ctx, int i, String name, boolean direct) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        if (hookActive(ctx, i)) {
            if (direct) return null;
            Object value;
            if (access.get()) value = hookRead(ctx, i, name, false);
            else if (access.virtual()) throw ctx.error("Error", "Property " + typedName(i, name) + " is write-only");
            else value = defined(slots[i]) ? value(slots[i]) : null;
            return indirectPlace(ctx, value, "Indirect modification of " + typedName(i, name) + " is not allowed");
        }
        if (direct) checkSetVisibility(ctx, i, "modify");
        return indirectPlace(ctx, defined(slots[i]) ? value(slots[i]) : null, "Cannot indirectly modify "
                + (access.setVisibility() == 4 ? "private" : "protected") + "(set) property " + typedName(i, name)
                + " from " + ctx.scopeName());
    }

    private boolean hookWrite(B1RequestContext ctx, int i, Object value) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        if (access == null) return false;
        checkSetVisibility(ctx, i, "modify");
        String name = layout.names[i];
        if (inPropertyHook(ctx, name)) return false;
        if (access.set()) {
            B1Callable hook = method(ctx, ctx.folded("$" + name + "::set"));
            release(ctx, hook.invoke1(ctx, this, value));
            return true;
        }
        if (access.virtual()) throw ctx.error("Error", "Property " + typedName(i, name) + " is read-only");
        return false;
    }

    /** zend_std_read_property past the fast path: BP_VAR_R, or BP_VAR_IS (quiet). The value is borrowed. */
    Object readSlow(B1RequestContext ctx, String name, boolean quiet) {
        int magic = magic();
        boolean get = (magic & B1Linkage.MAGIC_GET) != 0;
        int i = offset(ctx, name, quiet || get);
        boolean typed = false;
        if (i >= 0) {
            Object hooked = hookRead(ctx, i, name, quiet);
            if (hooked != B1Array.MISSING) return hooked;
            Object v = slots[i];
            if (defined(v)) return v instanceof B1Ref ref ? ref.get() : v;
            if (uninit(v)) return uninitialized(ctx, i, name, quiet, true);
            typed = typedSlot(v);
        } else if (i == DYNAMIC) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null) {
                Object virt = ds.readVirtual(ctx, this, name, quiet);
                if (virt != B1DateState.UNHANDLED) return virt;
            }
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) return value(dynValues[d]);
        } else if (!get) return null;
        if (quiet && (magic & B1Linkage.MAGIC_ISSET) != 0) {
            if (guarded(name, IN_ISSET)) return null;
            Object isset = callMagic(ctx, "__isset", IN_ISSET, name, null, false);
            boolean present = B1RequestContext.truth(isset);
            release(ctx, isset);
            if (!present) return null;
        }
        if (get) {
            if (!guarded(name, IN_GET)) {
                Object got = callMagic(ctx, "__get", IN_GET, name, null, false);
                if (typed) got = checkMagicType(ctx, i, name, got);
                return ctx.keep(got);
            }
            if (i == WRONG) offset(ctx, name, false);
        }
        return uninitialized(ctx, i, name, quiet, typed);
    }
    /** zend_verify_prop_assignable_by_ref (magic get context): __get's value for an unset typed property must
     * fit its type (coerced under __get's file's mode). Takes and returns the owned value. */
    private Object checkMagicType(B1RequestContext ctx, int i, String name, Object got) {
        String type = layout.declarations[i].type();
        if (type == null || type.equals("mixed") || got == null && type.startsWith("?")) return got;
        B1Callable get = method(ctx, "__get");
        Object coerced = B1Types.accept(ctx, got, type, get.strictTypes, owner(i));
        if (coerced != B1Types.REJECT) {
            if (coerced != got) { release(ctx, got); retain(coerced); }
            return coerced;
        }
        String given = ctx.typeName(got);
        release(ctx, got);
        throw ctx.error("TypeError", "Value of type " + given + " returned from " + definition.name()
                + "::__get() must be compatible with unset property " + ownerName(i) + "::$" + name + " of type "
                + B1Types.display(ctx, type, owner(i)));
    }
    private Object uninitialized(B1RequestContext ctx, int i, String name, boolean quiet, boolean typed) {
        if (quiet) return null;
        if (typed) throw ctx.error("Error", "Typed property " + typedName(i, name) + " must not be accessed before initialization");
        ctx.diagnostic("Warning", "Undefined property: " + definition.name() + "::$" + name);
        return null;
    }
    private String typedName(int i, String name) {
        return printed(i >= 0 ? ownerName(i) : definition.name()) + "::$" + name;
    }

    /** zend_std_write_property past the fast path; returns the assigned (or coerced) value. */
    Object writeSlowValue(B1RequestContext ctx, String name, B1Bytes key, Object value) {
        checkReadonlyReceiver(ctx);
        boolean set = (magic() & B1Linkage.MAGIC_SET) != 0;
        int i = offset(ctx, name, set);
        if (i >= 0) {
            Object v = slots[i];
            if (!set || defined(v) || uninit(v)) return assignValue(ctx, slots, i, value);
        } else if (i == DYNAMIC) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null && ds.writeVirtual(ctx, this, name, value)) return value;
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) return assignValue(ctx, dynValues, d, value);
        } else if (!set) return value;
        if (set) {
            if (!guarded(name, IN_SET)) {
                ctx.finishDiagnostic();
                release(ctx, callMagic(ctx, "__set", IN_SET, name, value, true));
                return value;
            }
            if (i == WRONG) { offset(ctx, name, false); return value; }
        }
        if (i >= 0) return assignValue(ctx, slots, i, value);
        int d = dynamic(name);
        if (d >= 0) return assignValue(ctx, dynValues, d, value);
        createDynamic(ctx, name, key, value, true);
        return value;
    }

    /** zend_std_write_property past the fast path; value borrowed, key the name's bytes when given as a string. */
    void writeSlow(B1RequestContext ctx, String name, B1Bytes key, Object value) {
        checkReadonlyReceiver(ctx);
        boolean set = (magic() & B1Linkage.MAGIC_SET) != 0;
        int i = offset(ctx, name, set);
        if (i >= 0) {
            Object v = slots[i];
            if (!set || defined(v) || uninit(v)) { assign(ctx, slots, i, value); return; }
        } else if (i == DYNAMIC) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null && ds.writeVirtual(ctx, this, name, value)) return;
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) { assign(ctx, dynValues, d, value); return; }
        } else if (!set) return;
        if (set) {
            if (!guarded(name, IN_SET)) {
                ctx.finishDiagnostic();
                release(ctx, callMagic(ctx, "__set", IN_SET, name, value, true));
                return;
            }
            if (i == WRONG) { offset(ctx, name, false); return; }
        }
        if (i >= 0) { assign(ctx, slots, i, value); return; }
        int d = dynamic(name);
        if (d >= 0) { assign(ctx, dynValues, d, value); return; }
        createDynamic(ctx, name, key, value, true);
    }

    /** zend_std_has_property with ZEND_PROPERTY_EXISTS (property_exists of an object): defined, no handler. */
    boolean exists(B1RequestContext ctx, String name) {
        int i = offset(ctx, name, true);
        if (i >= 0) return defined(slots[i]);
        if (i != DYNAMIC) return false;
        B1DateState ds = B1DateState.of(this);
        if (ds != null && ds.hasVirtualProperty(name)) return true;
        int d = dynamic(name);
        return d >= 0 && defined(dynValues[d]);
    }
    /** zend_std_has_property: isset() (empty: the value's truth, through __isset then __get). */
    boolean hasProperty(B1RequestContext ctx, String name, boolean empty) {
        int magic = magic();
        int i = offset(ctx, name, true);
        if (i >= 0) {
            Object hooked = hookRead(ctx, i, name, true);
            if (hooked != B1Array.MISSING) return found(hooked, empty);
            Object v = slots[i];
            if (defined(v)) return found(value(v), empty);
            if (uninit(v)) return false;
        } else if (i == DYNAMIC) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null && ds.hasVirtualProperty(name)) return ds.issetVirtual(this, name, empty);
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) return found(value(dynValues[d]), empty);
        }
        if ((magic & B1Linkage.MAGIC_ISSET) == 0 || guarded(name, IN_ISSET)) return false;
        Object isset = callMagic(ctx, "__isset", IN_ISSET, name, null, false);
        boolean result = B1RequestContext.truth(isset);
        release(ctx, isset);
        if (empty && result) {
            if ((magic & B1Linkage.MAGIC_GET) == 0 || guarded(name, IN_GET)) return false;
            Object got = callMagic(ctx, "__get", IN_GET, name, null, false);
            result = B1RequestContext.truth(got);
            release(ctx, got);
        }
        return result;
    }
    private static boolean found(Object value, boolean empty) {
        return empty ? B1RequestContext.truth(value) : value != null;
    }

    /** zend_std_unset_property. */
    public void unsetProperty(B1RequestContext ctx, String name) {
        checkReadonlyReceiver(ctx);
        boolean magic = (magic() & B1Linkage.MAGIC_UNSET) != 0;
        int i = offset(ctx, name, magic);
        if (i >= 0) {
            checkSetVisibility(ctx, i, "unset");
            if (hookActive(ctx, i)) throw ctx.error("Error", "Cannot unset hooked property " + typedName(i, name));
            Object v = slots[i];
            if (v instanceof B1Ref ref && ref.readonly()) {
                if (ref.defined()) {
                    if (!ref.reinitable())
                        throw ctx.error("Error", "Cannot unset readonly property " + ref.propertyName());
                    ref.checkReadonlyScope(ctx, "unset");
                    B1Ref emptied = ref.emptied();
                    slots[i] = emptied;
                    hasCounted = true;
                    ref.unbind(ctx);
                    return;
                }
                if (!ref.wasUnset()) {
                    ref.checkReadonlyScope(ctx, "unset");
                    ref.markUnset();
                    return;
                }
                if (!magic || guarded(name, IN_UNSET)) {
                    ref.checkReadonlyScope(ctx, "unset");
                    return;
                }
            } else if (defined(v)) {
                B1Ref emptied = v instanceof B1Ref ref ? ref.emptied() : unsetSlot(i);
                emptied.markUnset();
                slots[i] = emptied;
                hasCounted = true;
                if (v instanceof B1Ref ref) ref.unbind(ctx); else release(ctx, v);
                return;
            } else if (v instanceof B1Ref ref && !ref.wasUnset()) { ref.markUnset(); return; }
            else if (v == UNINIT) {
                slots[i] = unsetSlot(i);
                hasCounted = true;
                return;
            }
        } else if (i == DYNAMIC) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null && ds.unsetVirtual(ctx, this, name)) return;
            int d = dynamic(name);
            if (d >= 0) {
                boolean was = defined(dynValues[d]);
                removeDynamic(ctx, d);
                if (was) return;
            }
        } else if (!magic) return;
        if (magic) {
            if (!guarded(name, IN_UNSET)) release(ctx, callMagic(ctx, "__unset", IN_UNSET, name, null, false));
            else if (i == WRONG) offset(ctx, name, false);
        }
    }
    private void removeDynamic(B1RequestContext ctx, int d) {
        cachedVars = null;
        Object old = dynValues[d];
        int tail = dynCount - d - 1;
        System.arraycopy(dynNames, d + 1, dynNames, d, tail);
        System.arraycopy(dynKeys, d + 1, dynKeys, d, tail);
        System.arraycopy(dynValues, d + 1, dynValues, d, tail);
        dynCount--;
        dynNames[dynCount] = null; dynKeys[dynCount] = null; dynValues[dynCount] = null;
        if (dynIndex != null) {
            dynIndex.clear();
            for (int j = 0; j < dynCount; j++) dynIndex.put(dynNames[j], j);
        }
        if (old instanceof B1Ref ref) ref.unbind(ctx); else release(ctx, old);
    }

    /** Indirect write/ref fetch of a readonly property: returns a temporary place if it holds an object, else throws. */
    private B1Ref readonlyPlace(B1RequestContext ctx, B1Ref ref) {
        if (ref.defined()) {
            Object held = ref.get();
            if (held instanceof B1Object || held instanceof B1Closure) {
                B1Ref temp = new B1Ref();
                temp.adopt(retain(held));
                return ctx.keep(temp);
            }
        }
        throw ctx.error("Error", "Cannot indirectly modify readonly property " + ref.propertyName());
    }

    /** zend_std_get_property_ptr_ptr (rw: BP_VAR_RW, else BP_VAR_W): the property's place, or null when __get
     * must handle it (the caller then reads and writes through the handlers). */
    B1Ref placeOrNull(B1RequestContext ctx, String name, boolean rw) {
        return placeOrNull(ctx, name, rw, false);
    }
    /** direct: true for direct ++/-- and op= on the property itself (not indirect dim/ref fetch). */
    private B1Ref placeOrNull(B1RequestContext ctx, String name, boolean rw, boolean direct) {
        return placeOrNull(ctx, name, rw, direct, false);
    }
    /** foreach: FE_FETCH_RW over the object's properties (it checks no set visibility). */
    private B1Ref placeOrNull(B1RequestContext ctx, String name, boolean rw, boolean direct, boolean foreach) {
        checkReadonlyReceiver(ctx);
        boolean get = (magic() & B1Linkage.MAGIC_GET) != 0;
        int i = offset(ctx, name, get);
        if (i >= 0) {
            if (!foreach && (layout.access[i] & B1RequestContext.MethodSites.SPECIAL) != 0 && specialFetch(ctx, i))
                return specialPlace(ctx, i, name, direct);
            Object v = slots[i];
            if (defined(v)) {
                if (!direct && v instanceof B1Ref ref && ref.readonly()) return readonlyPlace(ctx, ref);
                return box(slots, i);
            }
            if (!get || guarded(name, IN_GET) || uninit(v)) {
                if (rw) {
                    if (typedSlot(v)) throw ctx.error("Error", "Typed property " + typedName(i, name) + " must not be accessed before initialization");
                    B1Ref ref = (B1Ref) v;
                    ref.setProperty(ctx, null);
                    ctx.deferredDiagnostic("Warning", "Undefined property: " + definition.name() + "::$" + name);
                    return ref;
                }
                if (v instanceof B1Ref ref && ref.readonly()) return readonlyPlace(ctx, ref);
                // an inline typed one boxes into its (undefined, typed) place
                B1Ref ref = box(slots, i);
                if (!ref.typed()) ref.setProperty(ctx, null);
                return ref;
            }
            return null;
        }
        if (i == DYNAMIC) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null && ds.hasVirtualProperty(name)) return ds.virtualPlace(ctx, this, name, direct);
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) return box(dynValues, d);
            if (!get || guarded(name, IN_GET)) {
                if (d >= 0) removeDynamic(ctx, d);
                B1Ref created = new B1Ref();
                createDynamic(ctx, name, null, created, false, !rw);
                created.setProperty(ctx, null);
                if (rw) ctx.deferredDiagnostic("Warning", "Undefined property: " + definition.name() + "::$" + name);
                return created;
            }
            return null;
        }
        if (!get) return ctx.keep(new B1Ref());
        return null;
    }
    /** ZEND_ASSIGN_REF to an object property ($o->p = &$x): replaces the slot with ref (checking readonly/visibility/type). */
    void bindProperty(B1RequestContext ctx, String name, B1Ref ref) {
        int i = offset(ctx, name, false);
        if (i >= 0) {
            Object old = slots[i];
            B1RequestContext.Property decl = layout.declarations[i];
            if (decl != null && decl.isReadonly()) {
                throw ctx.error("Error", "Cannot indirectly modify readonly property " + printed(ownerName(i)) + "::$" + name);
            }
            if (decl != null && decl.type() != null) {
                if (ref.defined()) {
                    Object coerced = B1Types.accept(ctx, ref.get(), decl.type(), ctx.strict(), owner(i));
                    if (coerced == B1Types.REJECT) {
                        throw ctx.error("TypeError", "Cannot assign " + ctx.typeName(ref.get())
                                + " to property " + printed(ownerName(i)) + "::$" + name
                                + " of type " + B1Types.display(ctx, decl.type(), owner(i)));
                    }
                    if (coerced != ref.get()) ref.set(ctx, coerced);
                }
                ref.declareType(ownerName(i), name, root(i), decl);
            }
            ref.markReference(ctx);
            ref.bind();
            slots[i] = ref;
            hasCounted = true;
            cachedVars = null;
            if (old instanceof B1Ref prev) prev.unbind(ctx);
            else release(ctx, old);
            return;
        }
        if (i == DYNAMIC) {
            ref.markReference(ctx);
            int d = dynamic(name);
            if (d >= 0) {
                Object old = dynValues[d];
                ref.bind();
                dynValues[d] = ref;
                hasCounted = true;
                cachedVars = null;
                if (old instanceof B1Ref prev) prev.unbind(ctx);
                else release(ctx, old);
            } else {
                createDynamic(ctx, name, null, ref, true, true);
            }
        }
    }

    /** FE_RESET_RW / FE_FETCH_RW over object properties: acquiring a reference to a readonly property always throws. */
    B1Ref foreachRefPlace(B1RequestContext ctx, String name) {
        int i = offset(ctx, name, true);
        if (i >= 0 && slots[i] instanceof B1Ref ref && ref.readonly())
            throw ctx.error("Error", "Cannot acquire reference to readonly property " + ref.propertyName());
        if (i == DYNAMIC && dynamic(name) < 0) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null) {
                B1Ref vp = ds.foreachVirtualPlace(ctx, this, name);
                if (vp != null) return vp;
            }
        }
        return placeOrNull(ctx, name, false, false, true);
    }
    private void checkReadonlyReceiver(B1RequestContext ctx) {
        B1DateState ds = B1DateState.of(this);
        if (ds != null && ds.readonlySource != null && count == 1) {
            throw ctx.error("Error", "Cannot modify readonly property " + ds.readonlySource);
        }
    }
    void guardReadonlySlots(String source) {
        for (int i = 0; i < slots.length; i++) {
            B1Ref ref = box(slots, i);
            ref.guardTemporaryReadonly(source);
        }
    }
    void unguardReadonlySlots() {
        for (int i = 0; i < slots.length; i++) {
            if (slots[i] instanceof B1Ref ref) {
                B1RequestContext.Property decl = layout.declarations[i];
                if (decl != null && (decl.type() != null || decl.isReadonly())) {
                    ref.declareType(ownerName(i), layout.names[i], root(i), decl);
                } else {
                    ref.detachProperty();
                }
            }
        }
    }
    /** Marks initialized readonly slots reinitable while __clone() runs, and clears them afterward. */
    boolean hasReadonly() { return layout.hasReadonly; }
    void setReinitable(boolean on) {
        if (!layout.hasReadonly) return;
        for (Object v : slots) if (v instanceof B1Ref ref && ref.readonly()) ref.setReinitable(on);
    }
    /** read_property(BP_VAR_W/RW/UNSET) through __get: a temporary place (a reference __get returned is the
     * place itself); writes to a value one are lost, as PHP's notice says. */
    private B1Ref overloadedPlace(B1RequestContext ctx, String name) {
        if (guarded(name, IN_GET)) {
            offset(ctx, name, false);
            ctx.diagnostic("Warning", "Undefined property: " + definition.name() + "::$" + name);
            return ctx.keep(new B1Ref());
        }
        Object got = callMagic(ctx, "__get", IN_GET, name, null, false);
        if (got instanceof B1Ref ref) return ctx.keep(ref);
        if (!(got instanceof B1Object))
            ctx.diagnostic("Notice", "Indirect modification of overloaded property " + definition.name() + "::$" + name + " has no effect");
        B1Ref temp = new B1Ref();
        temp.adopt(got);
        return ctx.keep(temp);
    }
    /** ZEND_ASSIGN_OBJ_OP: in place, or (zend_assign_op_overloaded_property) read through __get, written
     * through __set. The result is borrowed. */
    public Object assignOpProperty(B1RequestContext ctx, String name, int opcode, Object value) {
        B1Ref place = placeOrNull(ctx, name, true, true);
        if (place != null) {
            try {
                Object result = place.compound(ctx, opcode, value);
                ctx.finishDiagnostic();
                return result;
            } catch (Throwable failure) {
                B1Thrown.propagate(ctx.failedDiagnostic(failure));
                throw new AssertionError();
            }
        }
        Object old = readSlow(ctx, name, false);
        Object result = ctx.keep(ctx.arithmetic(opcode, old, value));
        writeSlow(ctx, name, null, result);
        return result;
    }
    /** ZEND_PRE/POST_INC/DEC_OBJ past the fast path. */
    private Object incrementSlow(B1RequestContext ctx, String name, boolean up, boolean prefix) {
        B1Ref place = placeOrNull(ctx, name, true, true);
        if (place != null) {
            if (ctx.hasDiagnostic()) return incrementDiagnostic(ctx, place, up, prefix);
            return place.increment(ctx, up, prefix);
        }
        Object old = retain(readSlow(ctx, name, false));
        Object next;
        try { next = ctx.keep(ctx.add(old, up ? 1L : -1L)); }
        catch (Throwable ex) { release(ctx, old); throw ex; }
        try { writeSlow(ctx, name, null, next); }
        catch (Throwable ex) { release(ctx, old); throw ex; }
        return prefix ? next : ctx.keep(old);
    }

    /** A property fetch held an exception: finish the increment before propagating it. */
    private static Object incrementDiagnostic(B1RequestContext ctx, B1Ref place, boolean up, boolean prefix) {
        try {
            Object result = place.increment(ctx, up, prefix);
            ctx.finishDiagnostic();
            return result;
        } catch (Throwable failure) {
            B1Thrown.propagate(ctx.failedDiagnostic(failure));
            throw new AssertionError();
        }
    }

    boolean has(String name) { return slot(name) >= 0 || dynamic(name) >= 0; }
    public Object read(String name) {
        int i = slot(name);
        if (i >= 0) return value(slots[i]);
        int d = dynamic(name);
        return d < 0 ? null : value(dynValues[d]);
    }
    /** Engine writes to Throwable's declared slots bypass userland visibility checks. */
    void writeInternal(B1RequestContext ctx, String name, Object next) {
        int id = slot(name);
        if (id < 0) throw new IllegalStateException("missing internal property " + name);
        assign(ctx, slots, id, next);
    }
    B1Ref reflectedSlot(B1RequestContext ctx, String name, String declaring) {
        for (int i = slots.length - 1; i >= 0; i--)
            if (layout.names[i].equals(name) && (declaring == null || declaring.equals(owner(i))))
                return box(slots, i);
        int d = dynamic(name);
        return d >= 0 ? box(dynValues, d) : null;
    }
    java.util.List<String> dynamicNames() {
        java.util.List<String> names = new java.util.ArrayList<>();
        for (int i = 0; i < dynCount; i++) if (defined(dynValues[i])) names.add(dynamicKey(i).toString());
        return names;
    }
    boolean accessible(B1RequestContext ctx,String name) {
        int i = slot(name);
        return i < 0 || visible(ctx,i);
    }
    boolean allowDynamicProperties() { return !definition.isReadonly() && !definition.isEnum(); }

    /** Initializes synthetic readonly properties ($name, and $value for backed enums) on a fresh enum case object. */
    /** An internal constructor's zend_update_property of a readonly property in its class's scope: false if it
     * is initialized already. */
    boolean initializeReadonly(B1RequestContext ctx, String name, Object value) {
        B1Ref ref = (B1Ref) slots[slot(name)];
        if (ref.defined()) return false;
        ref.setSerializedProperty(ctx, value);
        return true;
    }
    void initEnumCase(B1RequestContext ctx, B1Bytes caseName, Object backingValue) {
        constructing = false;
        ((B1Ref) slots[0]).setSerializedProperty(ctx, caseName);
        if (slots.length > 1) {
            Object stored = backingValue instanceof String s ? B1Bytes.ofUtf8(s) : backingValue;
            ((B1Ref) slots[1]).setSerializedProperty(ctx, stored);
        }
    }
    /** A defined, declared, visible property's value at a call site, or MISSING (the slow path decides). */
    Object readAt(B1RequestContext ctx, String name, int symbol) {
        int i = layout.slotAt(name, symbol);
        if (i < 0 || !visible(ctx, i) || access(i) != null) return B1Array.MISSING;
        Object v = slots[i];
        return v instanceof B1Ref ref ? ref.defined() ? ref.get() : B1Array.MISSING : v == UNINIT ? B1Array.MISSING : v;
    }
    /** isset of a defined, declared, visible property at a call site, or MISSING. */
    Object quietAt(B1RequestContext ctx, String name, int symbol) {
        return readAt(ctx, name, symbol);
    }
    /** $obj->name as a place at a call site. */
    public B1Ref propertyAt(B1RequestContext ctx, String name, int symbol) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && visible(ctx, i)) {
            Object v = slots[i];
            if (!(v instanceof B1Ref)) { if (v != UNINIT) return box(slots, i); }
            else {
                B1Ref ref = (B1Ref) v;
                if (ref.defined() && !ref.readonly()) return ref;
            }
        }
        return property(ctx, name);
    }
    /** ++/-- of $obj->name at a call site. A declared, visible property holding an int that does not overflow
     * changes in place; the property stays a plain slot (it is not boxed into a place). Everything else takes the
     * place path, as PHP's ZEND_PRE_INC_OBJ / POST_INC_OBJ do. */
    public Object incrementAt(B1RequestContext ctx, String name, int symbol, boolean up, boolean prefix) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && slots[i] instanceof Long old && visible(ctx, i)) {
            long x = old;
            if (up ? x != Long.MAX_VALUE : x != Long.MIN_VALUE) {
                Long next = up ? x + 1 : x - 1;
                slots[i] = next;
                return prefix ? next : old;
            }
        }
        if (i >= 0 && visible(ctx, i) && defined(slots[i])) return box(slots, i).increment(ctx, up, prefix);
        return incrementSlow(ctx, name, up, prefix);
    }
    /** $obj->name = value as an expression: returns the assigned (or coerced) value. */
    public Object writeAtValue(B1RequestContext ctx, String name, int symbol, Object value) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && visible(ctx, i) && defined(slots[i])) return assignValue(ctx, slots, i, value);
        return writeSlowValue(ctx, name, null, value);
    }
    /** $obj->name = value at a call site. */
    public void writeAt(B1RequestContext ctx, String name, int symbol, Object value) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && visible(ctx, i) && defined(slots[i])) { assign(ctx, slots, i, value); return; }
        writeSlow(ctx, name, null, value);
    }
    /** $obj->name[$key] = value or $obj->name[] = value at a call site, without boxing the property slot into B1Ref. */
    public void writePropertyDim(B1RequestContext ctx, String name, int symbol, Object key, boolean append, Object value) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && visible(ctx, i)) {
            Object slot = slots[i];
            if (plainDim(i, slot)) {
                Object next = B1Frame.writeDim(ctx, slot, key, append, value);
                slots[i] = next;
                if (counted(next)) hasCounted = true;
                return;
            }
        }
        propertyAt(ctx, name, symbol).writeElement(ctx, key, append, value);
    }
    /** Direct unset($this->prop[$key]) on a plain declared property holding a B1Array without boxing into B1Ref. */
    public void unsetPropertyDim(B1RequestContext ctx, String name, int symbol, Object key) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && visible(ctx, i)) {
            Object slot = slots[i];
            if (slot instanceof B1Array a) {
                Object canonical = ctx.arrayKey(key);
                if (a.unique()) { a.removeCanonical(ctx, canonical); return; }
                if (!a.contains(canonical)) return;
                B1Array copy = a.writable();
                try { copy.removeCanonical(ctx, canonical); }
                catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, copy, ex)); throw ex; }
                slots[i] = copy;
                hasCounted = true;
                a.release(ctx);
                return;
            }
        }
        B1Ref.unsetElementOf(existingProperty(ctx, name), ctx, key);
    }
    /** Whether a dim write may go to slot i's value in place: an untyped value, or an inline typed one holding an
     * array (it stays one); any other typed one takes its typed place, which checks the container it becomes. */
    private boolean plainDim(int i, Object slot) {
        return !(slot instanceof B1Ref) && (!layout.inlineTyped[i] || slot instanceof B1Array);
    }
    /** Non-volatile direct slot check for $this->prop inside the declaring class (17 B fast path). */
    boolean matchesOwnSlot(String name, String owner, int slot) {
        return layout.exactOwner == owner || matchesOwnSlotSub(name, owner, slot);
    }
    private boolean matchesOwnSlotSub(String name, String owner, int slot) {
        return slot < slots.length && layout.names[slot] == name
                && (layout.access[slot] == 1 || (layout.access[slot] & B1RequestContext.MethodSites.SPECIAL) == 0
                        && layout.owners[slot] == owner);
    }
    /** Non-volatile direct slot read for $this->prop inside the declaring class (handles plain and defined B1Ref). */
    /** Side-effect-free probe: a missing/uninitialized slot must be resolved only by the fallback. */
    Object peekThisSlot(String name, String owner, int slot) {
        if (!matchesOwnSlot(name, owner, slot)) return B1Array.MISSING;
        Object value = slots[slot];
        return value instanceof B1Ref ref ? ref.defined() ? ref.get() : B1Array.MISSING : value == UNINIT ? B1Array.MISSING : value;
    }
    public Object readThisSlot(B1RequestContext ctx, String name, String owner, int slot) {
        if (layout.exactOwner == owner) {
            Object v = slots[slot];
            if (!(v instanceof B1Ref)) { if (v != UNINIT) return v; }
            else if (((B1Ref) v).defined()) return ((B1Ref) v).get();
        }
        return readSlow(ctx, name, false);
    }
    public Object quietThisSlot(B1RequestContext ctx, String name, String owner, int slot) {
        if (layout.exactOwner == owner) {
            Object v = slots[slot];
            if (!(v instanceof B1Ref)) { if (v != UNINIT) return v; }
            else if (((B1Ref) v).defined()) return ((B1Ref) v).get();
        }
        return readSlow(ctx, name, true);
    }
    public Object writeThisSlotValue(B1RequestContext ctx, String name, String owner, int slot, Object value) {
        if (layout.exactOwner == owner && defined(slots[slot])) return assignValue(ctx, slots, slot, value);
        return writeSlowValue(ctx, name, null, value);
    }
    public void writeThisSlot(B1RequestContext ctx, String name, String owner, int slot, Object value) {
        if (layout.exactOwner == owner && defined(slots[slot])) { assign(ctx, slots, slot, value); return; }
        writeSlow(ctx, name, null, value);
    }
    public Object incrementThisSlot(B1RequestContext ctx, String name, String owner, int slot, boolean up, boolean prefix) {
        if (layout.exactOwner == owner) {
            Object raw = slots[slot];
            if (raw instanceof Long old) {
                long x = old.longValue();
                if (up ? x != Long.MAX_VALUE : x != Long.MIN_VALUE) {
                    Long next = B1Frame.boxLong(up ? x + 1L : x - 1L);
                    slots[slot] = next;
                    return prefix ? next : old;
                }
            }
        }
        return incrementSlow(ctx, name, up, prefix);
    }
    public void writePropertyDimSlot(B1RequestContext ctx, String name, String owner, int slot, Object key, boolean append, Object value) {
        if (layout.exactOwner == owner && !append && slots[slot] instanceof B1Array a && a.unique() && key instanceof Long n) {
            a.putLongSlow(ctx, n.longValue(), value);
            if (counted(value)) hasCounted = true;
            return;
        }
        writePropertyDimSlotSlow(ctx, name, owner, slot, key, append, value);
    }
    private void writePropertyDimSlotSlow(B1RequestContext ctx, String name, String owner, int slot, Object key, boolean append, Object value) {
        if (matchesOwnSlot(name, owner, slot)) {
            Object s = slots[slot];
            if (plainDim(slot, s)) {
                Object next = B1Frame.writeDim(ctx, s, key, append, value);
                slots[slot] = next;
                if (counted(next)) hasCounted = true;
                return;
            }
        }
        property(ctx, name).writeElement(ctx, key, append, value);
    }
    /** Unboxed-long-key version of writePropertyDimSlot for non-append writes ($this->prop[$i] = $v). */
    public void writePropertyDimSlotLong(B1RequestContext ctx, String name, String owner, int slot, long key, Object value) {
        if (matchesOwnSlot(name, owner, slot)) {
            Object s = slots[slot];
            if (s instanceof B1Array a && a.unique()) {
                a.put(ctx, key, value);
                if (counted(value)) hasCounted = true;
                return;
            }
            if (plainDim(slot, s)) {
                Object next = B1Frame.writeDim(ctx, s, B1Frame.boxLong(key), false, value);
                slots[slot] = next;
                if (counted(next)) hasCounted = true;
                return;
            }
        }
        property(ctx, name).writeElement(ctx, B1Frame.boxLong(key), false, value);
    }
    public void unsetPropertyDimSlot(B1RequestContext ctx, String name, String owner, int slot, Object key) {
        if (matchesOwnSlot(name, owner, slot) && slots[slot] instanceof B1Array a) {
            if (a.unique()) {
                if (key instanceof Long n) { a.removeLong(ctx, n.longValue()); return; }
                a.removeCanonical(ctx, ctx.arrayKey(key));
                return;
            }
            Object canonical = ctx.arrayKey(key);
            if (!a.contains(canonical)) return;
            B1Array copy = a.writable();
            try { copy.removeCanonical(ctx, canonical); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, copy, ex)); throw ex; }
            slots[slot] = copy;
            hasCounted = true;
            a.release(ctx);
            return;
        }
        B1Ref.unsetElementOf(existingProperty(ctx, name), ctx, key);
    }
    /** Unboxed-long-key version of unsetPropertyDimSlot: O(1) tail pop without boxing or arrayKey(). */
    public void unsetPropertyDimSlotLong(B1RequestContext ctx, String name, String owner, int slot, long key) {
        if (matchesOwnSlot(name, owner, slot) && slots[slot] instanceof B1Array a) {
            if (a.unique()) { a.removeLong(ctx, key); return; }
            if (!a.contains(key)) return;
            B1Array copy = a.writable();
            try { copy.removeLong(ctx, key); }
            catch (Throwable ex) { B1Thrown.propagate(B1Thrown.released(ctx, copy, ex)); throw ex; }
            slots[slot] = copy;
            hasCounted = true;
            a.release(ctx);
            return;
        }
        B1Ref.unsetElementOf(existingProperty(ctx, name), ctx, B1Frame.boxLong(key));
    }
    /** FETCH_OBJ_R of a defined property declared visible from the current scope, or MISSING for every other case. */
    Object readVisible(B1RequestContext ctx, String name) {
        int i = slot(name);
        if (i < 0 || !visible(ctx, i) || access(i) != null) return B1Array.MISSING;
        Object v = slots[i];
        return v instanceof B1Ref ref ? ref.defined() ? ref.get() : B1Array.MISSING : v == UNINIT ? B1Array.MISSING : v;
    }
    /** FETCH_OBJ_RW: an undefined property is created, then reported; __get's when the class has one. */
    public B1Ref propertyRW(B1RequestContext ctx,String name) {
        B1Ref place = placeOrNull(ctx, name, true);
        ctx.finishDiagnostic();
        return place != null ? place : overloadedPlace(ctx, name);
    }
    /** FETCH_OBJ_UNSET: an existing property, __get's, or null. */
    public B1Ref existingProperty(B1RequestContext ctx,String name) {
        checkReadonlyReceiver(ctx);
        boolean get = (magic() & B1Linkage.MAGIC_GET) != 0;
        int i = offset(ctx, name, get);
        if (i >= 0 && (layout.access[i] & B1RequestContext.MethodSites.SPECIAL) != 0 && specialFetch(ctx, i))
            return specialPlace(ctx, i, name, false);
        if (i >= 0 && defined(slots[i])) {
            if (slots[i] instanceof B1Ref ref && ref.readonly()) return readonlyPlace(ctx, ref);
            return box(slots, i);
        }
        if (i == DYNAMIC) {
            B1DateState ds = B1DateState.of(this);
            if (ds != null && ds.hasVirtualProperty(name)) return ds.virtualPlace(ctx, this, name, false);
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) return box(dynValues, d);
        }
        if (!get || i >= 0 && uninit(slots[i])) return null;
        return overloadedPlace(ctx, name);
    }
    private B1Ref box(Object[] table, int i) {
        Object v = table[i];
        if (v instanceof B1Ref ref) return ref;
        B1Ref ref = new B1Ref();
        // an inline typed slot's place checks its type from now on (an UNINIT one stays undefined, unset not)
        if (table == slots && layout.inlineTyped[i]) ref.typedAs(decl(i));
        if (v != UNINIT) ref.adopt(v);
        table[i] = ref;
        hasCounted = true;
        cachedVars = null;
        return ref;
    }
    /** FETCH_OBJ_W: the property's place (a new dynamic one), or __get's. */
    public B1Ref property(B1RequestContext ctx,String name) {
        B1Ref place = placeOrNull(ctx, name, false);
        return place != null ? place : overloadedPlace(ctx, name);
    }
    private void createDynamic(B1RequestContext ctx, String name, B1Bytes key, Object value) {
        createDynamic(ctx, name, key, value, false);
    }
    /** The guards (and the deprecation, which can run no PHP code) come first; only then is the value counted. */
    private void createDynamic(B1RequestContext ctx, String name, B1Bytes key, Object value, boolean count) {
        createDynamic(ctx, name, key, value, count, true);
    }
    private void createDynamic(B1RequestContext ctx, String name, B1Bytes key, Object value, boolean count, boolean finish) {
        if (!allowDynamicProperties())
            throw ctx.error("Error","Cannot create dynamic property " + printed(definition.name()) + "::$" + name);
        // PHP 8.2: user classes and internal classes without #[AllowDynamicProperties] deprecate creation (stdClass allows it).
        if ((definition.declaration() != null || B1Linkage.isSplClass(definition)
                || B1DateClasses.deprecatesDynamicProperties(definition.lower())) && !definition.allowDynamicProperties())
            ctx.deferredDiagnostic("Deprecated","Creation of dynamic property " + printed(definition.name()) + "::$" + name + " is deprecated");
        addDynamic(name, key, count ? retain(value) : value);
        if (finish) ctx.finishDiagnostic();
    }
    /**
     * The properties as php-src's property table lists them (zend_get_properties_for): the declared ones in layout
     * order, a protected one's name mangled "\0*\0name" and a private one's "\0Class\0name", then the dynamic
     * ones; name (the key's bytes as ISO-8859-1 chars), raw slot value, ... An undefined declared one isn't there,
     * nor is a virtual one (a hooked property without a backing value).
     */
    Object[] rawPropertyTable() { return propertyTableOf(null); }
    /** The property table json_encode reads (zend_std_get_properties_for, ZEND_PROP_PURPOSE_JSON): a public
     * property's get hook gives its value (a virtual one with a get hook is there too). */
    Object[] jsonPropertyTable(B1RequestContext ctx) {
        Object[] table = propertyTableOf(ctx);
        B1DateState ds = B1DateState.of(this);
        return ds != null ? B1DateState.withVirtualTable(ctx, ds, table) : table;
    }
    private Object[] propertyTableOf(B1RequestContext hooks) {
        Object[] table = new Object[(slots.length + dynCount) * 2];
        int n = 0;
        for (int i = 0; i < slots.length; i++) {
            pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
            if (access != null) {
                if (hooks != null && layout.visibility[i] == 1 && access.get() && hookActive(hooks, i)) {
                    table[n++] = mangled(i);
                    table[n++] = hookRead(hooks, i, layout.names[i], false);
                    continue;
                }
                if (access.virtual()) continue;
            }
            if (!defined(slots[i])) continue;
            table[n++] = mangled(i);
            table[n++] = slots[i];
        }
        for (int i = 0; i < dynCount; i++) {
            if (!defined(dynValues[i])) continue;
            table[n++] = new String(dynamicKey(i).raw(), java.nio.charset.StandardCharsets.ISO_8859_1);
            table[n++] = dynValues[i];
        }
        return n == table.length ? table : java.util.Arrays.copyOf(table, n);
    }

    B1Array rawDynamicAndDeclaredArray(B1RequestContext ctx) {
        Object[] table = rawPropertyTable();
        B1Array result = new B1Array(table.length / 2);
        for (int i = 0; i < table.length; i += 2) {
            Object raw = table[i + 1];
            if (raw instanceof B1Ref ref) raw = ref.get();
            result.put(ctx, B1Bytes.of(((String) table[i]).getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)), raw);
        }
        return result;
    }

    Object[] propertyTable(B1RequestContext ctx) {
        Object[] base = rawPropertyTable();
        B1DateState ds = B1DateState.of(this);
        return ds != null ? B1DateState.withVirtualTable(ctx, ds, base) : base;
    }

    // ---- serialize()'s and unserialize()'s properties by property-table key (B1CoreHost, W3-3b serialize) ----

    /** Slot i's property-table key: protected "\0*\0name", private "\0DeclaringClass\0name" (ISO-8859-1 chars). */
    private String mangled(int i) {
        String name = new String(layout.keys[i].raw(), java.nio.charset.StandardCharsets.ISO_8859_1);
        int visibility = layout.visibility[i];
        return visibility == 1 ? name : visibility == 2 ? "\0*\0" + name : "\0" + new String(ownerName(i).getBytes(
                java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.ISO_8859_1) + "\0" + name;
    }
    /** The declared slot whose property-table key (propertyTable's mangled name) is key, or -1. */
    private int declaredSlot(String key) {
        for (int i = 0; i < slots.length; i++) if (mangled(i).equals(key)) return i;
        return -1;
    }
    /** A dynamic property's name for a property-table key (its bytes, as $obj->$name names it). */
    private static String dynamicName(String key) {
        return B1Bytes.of(key.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)).toString();
    }
    /** The dynamic property a property-table key names, or -1 (a declared property's name is none). */
    private int dynamicSlot(String key) {
        String name = dynamicName(key);
        return slot(name) >= 0 ? -1 : dynamic(name);
    }
    /** SerializeCore's SLOT_* bits of a property-table key. */
    int serialSlot(String key) {
        int i = declaredSlot(key);
        if (i >= 0) {
            B1RequestContext.Property declaration = layout.declarations[i];
            return pl.codeloom.php.core.SerializeCore.SLOT_DECLARED
                    | (declaration != null && declaration.type() != null ? pl.codeloom.php.core.SerializeCore.SLOT_TYPED : 0)
                    | (defined(slots[i]) ? pl.codeloom.php.core.SerializeCore.SLOT_DEFINED : 0);
        }
        int d = dynamicSlot(key);
        return d >= 0 && defined(dynValues[d]) ? pl.codeloom.php.core.SerializeCore.SLOT_DEFINED : 0;
    }
    /** A property's value (dereferenced) by property-table key, or MISSING. */
    Object serialValue(String key) {
        int i = declaredSlot(key);
        Object slot = i >= 0 ? slots[i] : null;
        if (i < 0) {
            int d = dynamicSlot(key);
            if (d < 0) return pl.codeloom.php.core.PhpHost.MISSING;
            slot = dynValues[d];
        }
        return defined(slot) ? value(slot) : pl.codeloom.php.core.PhpHost.MISSING;
    }
    /**
     * Stores a borrowed value under a property-table key as unserialize() fills a property: the slot takes it (a
     * reference stored becomes the slot's), not the reference it held. A typed property checks it in strict mode
     * (php-src's TypeError leaves it uninitialized); a new key adds a dynamic property, unchecked (the core checked).
     * Returns the old value when the caller now owns it, else MISSING.
     */
    Object serialReplace(B1RequestContext ctx, String key, Object value) {
        int i = declaredSlot(key);
        if (i >= 0) {
            B1RequestContext.Property declaration = layout.declarations[i];
            Object old = slots[i];
            if (declaration != null && declaration.type() != null && !(old instanceof B1Ref)) {
                // an inline typed slot: checked in strict mode as below, stored in place
                if (value instanceof B1Ref) throw ctx.unsupported("unserialize() of a reference into a typed property");
                String type = declaration.type();
                Object stored = value;
                if (!type.equals("mixed") && !(value == null && type.startsWith("?"))) {
                    Object coerced = B1Types.accept(ctx, value, type, true, owner(i));
                    if (coerced == B1Types.REJECT) {
                        slots[i] = UNINIT;
                        release(ctx, old);
                        throw ctx.error("TypeError", "Cannot assign " + ctx.argumentType(value) + " to property "
                                + ownerName(i) + "::$" + layout.names[i] + " of type " + B1Types.display(ctx, type, owner(i)));
                    }
                    stored = coerced;
                }
                slots[i] = retain(stored);
                if (counted(stored)) hasCounted = true;
                return displaced(old);
            }
            if (declaration != null && declaration.type() != null) {
                B1Ref slot = (B1Ref) old;
                if (value instanceof B1Ref || slot.reference() && slot.shared())
                    throw ctx.unsupported("unserialize() of a reference into a typed property");
                String type = declaration.type();
                boolean nullable = type.startsWith("?");
                Object stored = value;
                if (!type.equals("mixed") && !(value == null && nullable)) {
                    Object coerced = B1Types.accept(ctx, value, type, true, owner(i));
                    if (coerced == B1Types.REJECT) {
                        slot.clear(ctx);
                        throw ctx.error("TypeError", "Cannot assign " + ctx.argumentType(value) + " to property "
                                + ownerName(i) + "::$" + layout.names[i] + " of type " + B1Types.display(ctx, type, owner(i)));
                    }
                    stored = coerced;
                }
                Object previous = slot.defined() ? retain(slot.get()) : null;
                slot.setSerializedProperty(ctx, stored);
                return displaced(previous);
            }
            slots[i] = retain(value);
            if (counted(value)) hasCounted = true;
            return displaced(old);
        }
        int d = dynamicSlot(key);
        if (d >= 0) {
            Object old = dynValues[d];
            cachedVars = null;
            dynValues[d] = retain(value);
            if (counted(value)) hasCounted = true;
            return displaced(old);
        }
        addDynamic(dynamicName(key), B1Bytes.of(key.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)), retain(value));
        return pl.codeloom.php.core.PhpHost.MISSING;
    }
    /** An old value the caller now owns: MISSING for one that holds no count. */
    private static Object displaced(Object old) {
        return uncounted(old) || old instanceof String ? pl.codeloom.php.core.PhpHost.MISSING : old;
    }
    /** ZVAL_MAKE_REF of a property by property-table key (a new dynamic one when there is none); borrowed. */
    B1Ref serialReference(B1RequestContext ctx, String key) {
        int i = declaredSlot(key);
        B1Ref ref;
        if (i >= 0) ref = box(slots, i);
        else {
            int d = dynamicSlot(key);
            if (d >= 0) ref = box(dynValues, d);
            else {
                ref = new B1Ref();
                addDynamic(dynamicName(key), B1Bytes.of(key.getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)), ref);
            }
        }
        ref.markReference(ctx);
        return ref;
    }
    /** The slot unset() leaves for declared slot i: undefined, marked unset, an inline typed one's declaration kept
     * (as B1Ref#emptied keeps a typed B1Ref's). */
    private B1Ref unsetSlot(int i) {
        B1Ref slot = new B1Ref();
        if (layout.inlineTyped[i]) slot.typedAs(decl(i));
        slot.markUnset();
        return slot;
    }
    /** zend_objects_clone_members: copy's slots take this object's values (a reference other holders share stays
     * shared, a singly held one is copied by value), its dynamic properties likewise, in order. */
    void copyMembers(B1RequestContext ctx, B1Object copy) {
        if (hasCounted) copy.hasCounted = true;
        for (int i = 0; i < slots.length; i++) {
            Object v = slots[i], old = copy.slots[i];
            if (v instanceof B1Ref ref && ref.reference() && ref.shared()) {
                ref.bind();
                copy.slots[i] = ref;
                copy.hasCounted = true;
            } else if (!defined(v)) {
                boolean unset = v instanceof B1Ref ref && ref.wasUnset();
                if (!unset && (old == UNINIT || old instanceof B1Ref r && !r.defined())) continue;
                copy.slots[i] = old instanceof B1Ref r ? r.emptied() : copy.unsetSlot(i);
                copy.hasCounted = true;
            } else {
                Object value = value(v);
                if (old instanceof B1Ref typed) {
                    B1Ref slot = typed.emptied();
                    slot.adopt(retain(value));
                    copy.slots[i] = slot;
                    copy.hasCounted = true;
                } else {
                    copy.slots[i] = retain(value);
                    if (counted(value)) copy.hasCounted = true;
                }
            }
            if (old instanceof B1Ref r) r.unbind(ctx); else release(ctx, old);
        }
        for (int i = 0; i < dynCount; i++) {
            Object v = dynValues[i];
            if (v instanceof B1Ref ref && ref.reference() && ref.shared()) ref.bind();
            else v = retain(value(v));
            copy.addDynamic(dynNames[i], dynKeys[i], v);
        }
    }
    /** Set while this object's properties are being compared (Z_PROTECT_RECURSION). */
    private boolean comparing;
    /** zend_std_compare_objects of two objects of one class: the declared slots in order (an undefined one against
     * a defined one is uncomparable), or with dynamic properties the property tables (zend_compare_symbol_tables). */
    int compareMembers(B1RequestContext ctx, B1Object other) {
        if (comparing) throw ctx.error("Error", "Nesting level too deep - recursive dependency?");
        comparing = true;
        try {
            if (this instanceof B1InternalObject a && other instanceof B1InternalObject b
                    && a.internal() instanceof B1RequestContext.SensitiveValueState sa
                    && b.internal() instanceof B1RequestContext.SensitiveValueState sb) {
                if (sa.isInitialized() != sb.isInitialized()) return 1;
                return sa.isInitialized() ? ctx.order(sa.peek(), sb.peek()) : 0;
            }
            if (dynCount == 0 && other.dynCount == 0) {
                for (int i = 0; i < slots.length; i++) {
                    Object p1 = slots[i], p2 = other.slots[i];
                    if (defined(p1)) {
                        if (!defined(p2)) return 1;
                        int r = ctx.order(value(p1), value(p2));
                        if (r != 0) return r;
                    } else if (defined(p2)) return 1;
                }
                return 0;
            }
            Object[] t1 = propertyTable(ctx), t2 = other.propertyTable(ctx);
            if (t1.length != t2.length) return t1.length < t2.length ? -1 : 1;
            java.util.HashMap<Object, Object> second = new java.util.HashMap<>();
            for (int i = 0; i < t2.length; i += 2) second.put(t2[i], t2[i + 1]);
            for (int i = 0; i < t1.length; i += 2) {
                if (!second.containsKey(t1[i])) return 1;
                int r = ctx.order(value(t1[i + 1]), value(second.get(t1[i])));
                if (r != 0) return r;
            }
            return 0;
        } finally { comparing = false; }
    }
    /** GC_ADD_FLAGS(obj, IS_OBJ_DESTRUCTOR_CALLED): the destructor won't run. */
    void suppressDestructor(B1RequestContext ctx) {
        if (destructed) return;
        destructed = true;
        ctx.forget(this);
    }
    /** The Error a call of a method the object's class lacks raises (an incomplete object's says why). */
    B1Thrown undefinedMethod(B1RequestContext ctx, String name) {
        return ctx.error("Error", "Call to undefined method " + ctx.typeName(this) + "::" + name + "()");
    }

    B1Array publicProperties(B1RequestContext ctx) {
        B1DateState ds = B1DateState.of(this);
        // Declared names of one layout are distinct, and so are dynamic names; distinct names are distinct
        // array keys. A mix of both builds the indexed array, which merges like PHP's hash would.
        if (slots.length == 0 || dynCount == 0 && layout.distinctNames) {
            B1Array distinct = distinctProperties(ctx);
            return ds != null && ds.exposesInObjectVars() ? B1DateState.withObjectVars(ctx, ds, distinct) : distinct;
        }
        B1Array result = B1Array.hashed(slots.length + dynCount);

        for (int i = 0; i < slots.length; i++) {
            if (layout.access[i] != 1 && reach(ctx, i, layout.names[i], true) != i) continue;
            Object v = propertyValue(ctx, i);
            if (v == B1Array.MISSING) continue;
            result.put(ctx,layout.keys[i],v);
        }
        for (int i = 0; i < dynCount; i++) {
            Object v = dynValues[i];
            if (v instanceof B1Ref ref) { if (!ref.defined()) continue; v = ref.get(); }
            result.put(ctx,dynamicKey(i),v);
        }
        return ds != null && ds.exposesInObjectVars() ? B1DateState.withObjectVars(ctx, ds, result) : result;
    }
    /**
     * foreach's properties (get_object_vars'). A dynamic property unserialize() named with a mangled key
     * ("\0*\0name") foreach would give as its unmangled name, which this table doesn't: B1 declines.
     */
    B1Array foreachProperties(B1RequestContext ctx) {
        for (int i = 0; i < dynCount; i++)
            if (dynNames[i].startsWith("\0")) throw ctx.unsupported("foreach over a property unserialize() named with a mangled key");
        return publicProperties(ctx);
    }
    /** Whether any dynamic property has a canonical integer-string name ("0", "123"): foreach yields string keys. */
    boolean hasNumericDynamicProperty() {
        for (int i = 0; i < dynCount; i++) {
            if (defined(dynValues[i]) && dynamicKey(i).arrayKey() instanceof Long) return true;
        }
        return false;
    }
    private B1Array distinctProperties(B1RequestContext ctx) {
        if (slots.length == 0 && !hasCounted) {
            B1Array cached = cachedVars;
            if (cached != null) return cached;
            int n = dynCount;
            if (n == 0) return new B1Array(0);
            Object[] ks = new Object[n];
            Object[] vs = java.util.Arrays.copyOf(dynValues, n);
            long next = 0;
            boolean hasInt = false;
            for (int i = 0; i < n; i++) {
                Object canonical = dynamicKey(i).arrayKey();
                ks[i] = canonical;
                if (canonical instanceof Long l && (!hasInt || l >= next)) {
                    next = l == Long.MAX_VALUE ? l : l + 1;
                    hasInt = true;
                }
            }
            cached = B1Array.unindexedScalars(ks, vs, n, next, hasInt).freeze();
            cachedVars = cached;
            return cached;
        }
        B1Array result = B1Array.unindexed(slots.length + dynCount);

        for (int i = 0; i < slots.length; i++) {
            if (layout.access[i] != 1 && reach(ctx, i, layout.names[i], true) != i) continue;
            Object v = propertyValue(ctx, i);
            if (v == B1Array.MISSING) continue;
            result.appendDistinct(layout.keys[i].arrayKey(), v);
        }
        for (int i = 0; i < dynCount; i++) {
            Object v = dynValues[i];
            if (v instanceof B1Ref ref) { if (!ref.defined()) continue; v = ref.get(); }
            result.appendDistinct(dynamicKey(i).arrayKey(), v);
        }
        return result;
    }
    /** Whether a declared property has a get hook: foreach then reads each property as it reaches it, running the
     * hook at that step (zend_hooked_object_get_iterator), instead of from a table built up front. */
    boolean hookedIteration() {
        for (int i = 0; i < slots.length; i++) {
            pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
            if (access != null && access.get()) return true;
        }
        return false;
    }
    /** The hooked foreach's step from position pos (declared slots, then dynamic properties): the next visible defined
     * property as {next position, key, borrowed value}, or null at the end. */
    Object[] hookedEntry(B1RequestContext ctx, int pos) {
        for (; pos < slots.length; pos++) {
            if (layout.access[pos] != 1 && reach(ctx, pos, layout.names[pos], true) != pos) continue;
            Object v = propertyValue(ctx, pos);
            if (v != B1Array.MISSING) return new Object[]{pos + 1, layout.keys[pos], v};
        }
        for (int d = pos - slots.length; d < dynCount; d++) {
            if (dynNames[d].startsWith("\0")) throw ctx.unsupported("foreach over a property unserialize() named with a mangled key");
            Object v = dynValues[d];
            if (v instanceof B1Ref ref) { if (!ref.defined()) continue; v = ref.get(); }
            return new Object[]{slots.length + d + 1, dynamicKey(d), v};
        }
        return null;
    }
    /** A declared property's value as get_object_vars and foreach read it (through an active get hook), or MISSING
     * for an undefined one and a virtual one without a get hook. */
    private Object propertyValue(B1RequestContext ctx, int i) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        if (access != null) {
            if (access.get() && hookActive(ctx, i)) return hookRead(ctx, i, layout.names[i], false);
            if (access.virtual()) return B1Array.MISSING;
        }
        Object v = slots[i];
        if (v instanceof B1Ref ref) return ref.defined() ? ref.get() : B1Array.MISSING;
        return v == UNINIT ? B1Array.MISSING : v;
    }
    /** A hooked property without a backing value: no property table lists it. */
    private boolean virtualSlot(int i) {
        pl.codeloom.php.ir.IrUnit.PropertyAccess access = access(i);
        return access != null && access.virtual();
    }
    void dump(B1RequestContext ctx,B1Dump dump,int depth) {
        if (definition.isEnum()) {
            ctx.echo("enum(" + definition.name() + "::" + read("name") + ")\n");
            return;
        }
        var debug = method(ctx,"__debuginfo");
        if (debug != null) {
            Object result = debug.invoke0(ctx,this);
            try {
                if (result == null) ctx.echo("object(" + definition.name() + ")#" + id + " (0) {\n" + "  ".repeat(depth) + "}\n");
                else if (result instanceof B1Array props) dump.object(definition.name(),id,props,depth);
                else throw ctx.error("TypeError","__debuginfo() must return an array");
            } finally { release(ctx,result); }
            return;
        }
        B1DateState ds = B1DateState.of(this);
        java.util.List<Object> virt = null;
        if (ds != null) {
            virt = new java.util.ArrayList<>(20);
            ds.appendVirtualEntries(ctx, virt);
        }
        long count = virt != null ? virt.size() / 2 : 0;
        for (int i = 0; i < slots.length; i++) if (defined(slots[i]) && !virtualSlot(i)) count++;
        for (int i = 0; i < dynCount; i++) if (defined(dynValues[i])) count++;
        ctx.echo("object(" + definition.name() + ")#" + id + " (" + count + ") {\n");
        String indent = "  ".repeat(depth + 1);
        for (int i = 0; i < slots.length; i++) {
            String name = layout.names[i];
            Object v = slots[i];
            if (virtualSlot(i) || !defined(v) && !typedSlot(v)) continue;
            String visibility = switch (layout.visibility[i]) {
                case 2 -> ":protected";
                case 4 -> ":\"" + ownerName(i) + "\":private";
                default -> "";
            };
            ctx.echo(indent + "[\"" + name + "\"" + visibility + "]=>\n");
            if (defined(v)) dump.value(v,depth+1);
            else ctx.echo(indent + "uninitialized(" + layout.declarations[i].type() + ")\n");
        }
        for (int i = 0; i < dynCount; i++) {
            if (!defined(dynValues[i])) continue;
            ctx.echo(indent + "[");
            dumpName(ctx, dynamicKey(i).raw());
            ctx.echo("]=>\n");
            dump.value(dynValues[i],depth+1);
        }
        if (virt != null) {
            for (int i = 0; i < virt.size(); i += 2) {
                ctx.echo(indent + "[\"" + virt.get(i) + "\"]=>\n");
                dump.value(virt.get(i + 1), depth + 1);
            }
        }
        ctx.echo("  ".repeat(depth) + "}\n");
    }
    /**
     * php_object_property_dump's name of a dynamic property: a mangled one (unserialize() makes them) unmangled,
     * as "name":protected or "name":"Class":private; zend_unmangle_property_name's notice for a broken one.
     */
    static void dumpName(B1RequestContext ctx, byte[] key) {
        if (key.length == 0 || key[0] != 0) { ctx.echo("\""); ctx.echo(B1Bytes.of(key)); ctx.echo("\""); return; }
        int end = 1;
        while (end < key.length && key[end] != 0) end++;
        if (key.length < 3 || key[1] == 0 || end >= key.length - 1) {
            ctx.diagnostic("Notice", key.length < 3 || key[1] == 0 ? "Illegal member variable name" : "Corrupt member variable name");
            ctx.echo("\""); ctx.echo(B1Bytes.of(key)); ctx.echo("\"");
            return;
        }
        int nameStart = end + 1;
        int anonymous = nameStart;
        while (anonymous < key.length && key[anonymous] != 0) anonymous++;
        // an anonymous class's name holds a NUL: the property's name follows the second one
        if (anonymous < key.length) nameStart = anonymous + 1;
        byte[] name = java.util.Arrays.copyOfRange(key, nameStart, key.length);
        int nul = 0;
        while (nul < name.length && name[nul] != 0) nul++;
        ctx.echo("\""); ctx.echo(B1Bytes.of(java.util.Arrays.copyOf(name, nul))); ctx.echo("\"");
        if (key[1] == '*') ctx.echo(":protected");
        else { ctx.echo(":\""); ctx.echo(B1Bytes.of(java.util.Arrays.copyOfRange(key, 1, end))); ctx.echo("\":private"); }
    }
    public void write(B1RequestContext ctx, String name, Object value) {
        writeResolved(ctx, name, slot(name), null, value);
    }
    /** $obj->$name = value: the name is any PHP value; a string keeps its bytes as the property's array key. */
    public void writeNamed(B1RequestContext ctx, Object nameValue, Object value) {
        if (nameValue instanceof B1Bytes bytes) {
            int i = layout.slotOf(bytes);
            if (i >= 0 && layout.access[i] == 1 && access(i) == null && !layout.inlineTyped[i]) {
                Object old = slots[i];
                if (!(old instanceof B1Ref)) {
                    if (retainCheck(value)) hasCounted = true;
                    slots[i] = value;
                    release(ctx, old);
                    return;
                }
            }
            writeResolved(ctx, bytes.toString(), i, bytes, value);
        } else writeConverted(ctx, nameValue, value);
    }
    /** $obj->$name with a name that must be converted. As in PHP the object and the value stay borrowed from their
     * variables while __toString runs, so code there that drops them runs their destructors at that point. PHP's
     * write then lands in freed memory; here a write into a freed object, or of a freed value, does nothing (no
     * value is kept alive by an unreachable object, no freed object comes back). The name stays counted. */
    private void writeConverted(B1RequestContext ctx, Object nameValue, Object value) {
        retain(nameValue);
        Throwable pending = null;
        String name = null;
        try { name = ctx.string(nameValue); }
        catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(B1Thrown.released(ctx, nameValue, pending));
        if (count == 0 || value instanceof B1Object o && o.count == 0 || value instanceof B1Array a && a.gcCount() == 0
                || value instanceof B1Closure f && f.gcCount() == 0) return;
        writeResolved(ctx, name, slot(name), null, value);
    }
    /** The write once the name and its declared slot (or -1) are known; key is the name as bytes when it was given
     * as a string. */
    private void writeResolved(B1RequestContext ctx, String name, int i, B1Bytes key, Object value) {
        if (i >= 0 && visible(ctx,i) && defined(slots[i])) { assign(ctx, slots, i, value); return; }
        if (i < 0) {
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) { assign(ctx, dynValues, d, value); return; }
        }
        writeSlow(ctx, name, key, value);
    }
    public Object writeNamedValue(B1RequestContext ctx, Object nameValue, Object value) {
        if (nameValue instanceof B1Bytes bytes) {
            int i = layout.slotOf(bytes);
            if (i >= 0 && layout.access[i] == 1 && access(i) == null && !layout.inlineTyped[i]) {
                Object old = slots[i];
                if (!(old instanceof B1Ref)) {
                    if (retainCheck(value)) hasCounted = true;
                    slots[i] = value;
                    release(ctx, old);
                    return value;
                }
            }
            return writeResolvedValue(ctx, bytes.toString(), i, bytes, value);
        }
        return writeConvertedValue(ctx, nameValue, value);
    }
    private Object writeConvertedValue(B1RequestContext ctx, Object nameValue, Object value) {
        retain(nameValue);
        Throwable pending = null;
        String name = null;
        try { name = ctx.string(nameValue); }
        catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(B1Thrown.released(ctx, nameValue, pending));
        if (count == 0 || value instanceof B1Object o && o.count == 0 || value instanceof B1Array a && a.gcCount() == 0
                || value instanceof B1Closure f && f.gcCount() == 0) return value;
        return writeResolvedValue(ctx, name, slot(name), null, value);
    }
    private Object writeResolvedValue(B1RequestContext ctx, String name, int i, B1Bytes key, Object value) {
        if (i >= 0 && visible(ctx,i) && defined(slots[i])) return assignValue(ctx, slots, i, value);
        if (i < 0) {
            int d = dynamic(name);
            if (d >= 0 && defined(dynValues[d])) return assignValue(ctx, dynValues, d, value);
        }
        return writeSlowValue(ctx, name, key, value);
    }
    private Object assignValue(B1RequestContext ctx, Object[] table, int i, Object value) {
        if (table == slots && hookWrite(ctx, i, value)) return value;
        if (table == dynValues) cachedVars = null;
        Object old = table[i];
        if (old instanceof B1Ref ref) return ref.setPropertyValue(ctx, value);
        if (table == slots && layout.inlineTyped[i]) {
            value = typed(ctx, i, value);
            old = table[i];
            if (old instanceof B1Ref ref) return ref.setPropertyValue(ctx, value);
        }
        if (retainCheck(value)) hasCounted = true;
        table[i] = value;
        release(ctx, old);
        return value;
    }
    private void assign(B1RequestContext ctx, Object[] table, int i, Object value) {
        if (table == slots && hookWrite(ctx, i, value)) return;
        if (table == dynValues) cachedVars = null;
        Object old = table[i];
        if (old instanceof B1Ref ref) { ref.setProperty(ctx, value); return; }
        if (table == slots && layout.inlineTyped[i]) {
            value = typed(ctx, i, value);
            old = table[i];
            if (old instanceof B1Ref ref) { ref.setProperty(ctx, value); return; }
        }
        if (retainCheck(value)) hasCounted = true;
        table[i] = value;
        release(ctx, old);
    }

    /** Retains value if counted and returns true iff value is counted (single check for container writes). <= 25 B. */
    static boolean retainCheck(Object value) {
        if (value == null || value instanceof B1Bytes || value instanceof Long) return false;
        return retainCheckOther(value);
    }
    private static boolean retainCheckOther(Object value) {
        if (value instanceof B1Array a) { a.retain(); return true; }
        if (value instanceof B1Object o) { o.count++; return true; }
        if (value instanceof B1Counted || value instanceof pl.codeloom.php.core.PhpResource) { retainRare(value); return true; }
        return false;
    }

    /** <= 25 B (C2 MaxInlineSize): uncounted scalars exit immediately via concrete final-class checks. */
    public static Object retain(Object value) {
        if (value == null || value instanceof B1Bytes || value instanceof Long) return value;
        return retainOther(value);
    }
    private static Object retainOther(Object value) {
        if (value instanceof B1Array a) a.retain();
        else if (value instanceof B1Object o) o.count++;
        else retainRare(value);
        return value;
    }
    private static void retainRare(Object value) {
        if (value instanceof B1Ref ref) ref.bind();
        else if (value instanceof B1Closure c) c.retain();
        else if (value instanceof pl.codeloom.php.core.PhpResource r) r.retain();
    }

    /** <= 24 B (C2 MaxInlineSize). */
    public static void release(B1RequestContext ctx, Object value) {
        if (value == null || value instanceof B1Bytes || value instanceof Long) return;
        releaseOther(ctx, value);
    }
    /** <= 34 B (C2 MaxInlineSize). */
    static void releaseOther(B1RequestContext ctx, Object value) {
        if (value instanceof B1Array a) a.release(ctx);
        else if (value instanceof B1Object o) o.drop(ctx);
        else if (value instanceof B1Counted || value instanceof pl.codeloom.php.core.PhpResource) releaseRare(ctx, value);
    }
    static void releaseCounted(B1RequestContext ctx, Object value) { releaseOther(ctx, value); }
    private static void releaseRare(B1RequestContext ctx, Object value) {
        if (value instanceof B1Ref ref) ref.unbind(ctx);
        else if (value instanceof B1Closure c) c.release(ctx);
        else if (value instanceof pl.codeloom.php.core.PhpResource r) B1Resources.released(ctx, r);
        else if (value instanceof B1Array.Cursor it) it.array.release(ctx);
        else if (value instanceof B1Array.RefCursor it) it.source.unbind(ctx);
        else if (value instanceof B1Generator.Cursor it) {
            try { release(ctx, it.generator); } finally { ctx.releaseObjectId(it.handle); }
        }
        else if (value instanceof B1IteratorCursor it) B1Thrown.propagate(it.release(ctx));
        else if (value instanceof B1SplArrayRefCursor it) it.release(ctx);
        else if (value instanceof B1PropertyRefCursor it) release(ctx, it.object);
        else if (value instanceof B1WeakClasses.WeakMapRefCursor it) it.release(ctx);
        else if (value instanceof B1ArgCollector col) col.release(ctx);
    }

    private void drop(B1RequestContext ctx) {
        int remaining = --count;
        if (remaining == 0) dropZero(ctx);
        else if (remaining < 0 || gcState >= 0) dropNonZero(ctx, remaining);
    }
    private void dropZero(B1RequestContext ctx) {
        if (!hasCounted && pins == 0 && gcState >= 0 && getClass() == B1Object.class && !definition.magic(B1Linkage.MAGIC_DESTRUCT)) {
            ctx.releaseObjectId(id);
            return;
        }
        dropSlow(ctx);
    }
    private void dropNonZero(B1RequestContext ctx, int remaining) {
        if (remaining < 0) throw new IllegalStateException("negative PHP refcount");
        // nothing counted in it (a WeakMap key's entry is an edge too): it can't be on a cycle
        if (!hasCounted && !B1WeakClasses.mapKey(ctx, id)) ctx.cycles.scalarDropped(this);
        else ctx.cycles.dropped(ctx, this, remaining);
    }
    private void dropSlow(B1RequestContext ctx) {
        if (gcState != 0) ctx.cycles.dropped(ctx,this,0);
        disposeIfUnheld(ctx);
    }

    private static void releaseElements(B1RequestContext ctx, Iterable<?> elements) {
        Throwable pending = null;
        for (Object item : elements) {
            try { release(ctx, item); }
            catch (Throwable next) { pending = B1Thrown.chain(ctx, next, pending); }
        }
        B1Thrown.propagate(pending);
    }

    public int gcCount() { return count; }
    public void gcEdges(java.util.function.Consumer<Object> visit) {
        if (!hasCounted) return;
        for (Object v : slots) visit.accept(v);
        for (int i = 0; i < dynCount; i++) visit.accept(dynValues[i]);
    }
    /** A value whose release and detach do nothing. */
    private static boolean uncounted(Object v) {
        return !counted(v);
    }
    void clear(B1RequestContext ctx) {
        cachedVars = null;
        if (!hasCounted) {
            java.util.Arrays.fill(slots, null);
            if (dynCount != 0) java.util.Arrays.fill(dynValues, 0, dynCount, null);
            dynCount = 0;
            dynIndex = null;
            return;
        }
        boolean plain = true;
        for (int i = 0; plain && i < slots.length; i++) plain = uncounted(slots[i]);
        for (int i = 0; plain && i < dynCount; i++) plain = uncounted(dynValues[i]);
        if (plain) {
            java.util.Arrays.fill(slots, null);
            if (dynCount != 0) java.util.Arrays.fill(dynValues, 0, dynCount, null);
            dynCount = 0;
            dynIndex = null;
            return;
        }
        var values = new java.util.ArrayList<Object>(slots.length + dynCount);
        for (int i = 0; i < slots.length; i++) { values.add(slots[i]); slots[i] = null; }
        for (int i = 0; i < dynCount; i++) { values.add(dynValues[i]); dynValues[i] = null; }
        dynCount = 0;
        dynIndex = null;
        for (Object v : values) if (v instanceof B1Ref ref) ref.detachProperty();
        releaseElements(ctx,values);
    }

    boolean uniquelyHeld() { return count == 1; }

    void disposeIfUnheld(B1RequestContext ctx) {
        if (count != 0) return;
        Throwable pending = null;
        try { destruct(ctx); } catch (Throwable ex) { pending = ex; }
        if (count == 0) pending = pins == 0 ? free(ctx, pending) : releaseCounted(ctx, pending, null);
        B1Thrown.propagate(pending);
    }
    /**
     * php-src's free_obj of an object a builtin still uses (pinned, its count gone): the properties holding counted
     * values are released now, their destructors running here as php-src's do; the ones holding scalars stay
     * readable, as the freed object's memory does for php-src's later calls. Every property reference stops being
     * typed, a kept one too (zend_object_std_dtor's ZEND_REF_DEL_TYPE_SOURCE): a variable still bound to it takes
     * any value. {@link #unpinned} frees the rest. The references kept go into {@code kept} (when given).
     */
    private Throwable releaseCounted(B1RequestContext ctx, Throwable pending, java.util.Set<B1Ref> kept) {
        java.util.ArrayList<Object> values = new java.util.ArrayList<>();
        for (int i = 0; i < slots.length; i++) slots[i] = releasable(slots[i], values, kept);
        for (int i = 0; i < dynCount; i++) dynValues[i] = releasable(dynValues[i], values, kept);
        try { releaseElements(ctx, values); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        return pending;
    }
    /** A slot of a dying pinned object: what it keeps (a scalar), its counted value moved to values. */
    private static Object releasable(Object slot, java.util.ArrayList<Object> values, java.util.Set<B1Ref> kept) {
        if (slot instanceof B1Ref ref) ref.detachProperty();
        if (scalar(slot)) {
            if (kept != null && slot instanceof B1Ref ref) kept.add(ref);
            return slot;
        }
        values.add(slot);
        return null;
    }
    /**
     * The collector's release of a garbage object's properties (zend_gc frees its members): one a builtin's callback
     * still binds (pinned) keeps its scalars, as {@link #disposeIfUnheld} keeps them, for the builtin's later calls.
     * The references it keeps (a typed or once referenced property's) go into {@code kept}: the collector must not
     * clear them, they stay the object's until {@link #unpinned} frees it.
     */
    void clearGarbage(B1RequestContext ctx, java.util.Set<B1Ref> kept) {
        if (pins == 0) clear(ctx);
        else B1Thrown.propagate(releaseCounted(ctx, null, kept));
    }
    /** A property value that holds nothing counted (a typed or referenced one through its slot). */
    private static boolean scalar(Object v) {
        Object value = v instanceof B1Ref ref ? ref.get() : v;
        return uncounted(value) || value instanceof String;
    }
    /** The destructed object's properties released and its id given back. */
    private Throwable free(B1RequestContext ctx, Throwable pending) {
        try { clear(ctx); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        if (gcState != 0) ctx.cycles.dropped(ctx,this,0);
        if (this instanceof B1InternalObject internal) pending = internal.freeInternal(ctx, pending);
        // zend_objects_store_del: zend_weakrefs_notify frees the object's WeakMap values, whose destructors may
        // throw after the object's own did: the newer exception gets the earlier one as its previous
        try { ctx.releaseObjectId(id); } catch (Throwable ex) { pending = B1Thrown.chain(ctx, ex, pending); }
        return pending;
    }

    /**
     * Pins the object a builtin's callback resolved to (null: none) for the builtin's calls. As php-src's
     * zend_fcall_info_cache it doesn't count: clearing the object's last variable (through a reference, as with
     * {@code [&$obj, 'method']}) runs its destructor there, even mid-call. The builtin's later calls still reach the
     * object, as php-src's do, so its properties stay until {@link #unpinned} gives the last pin up.
     */
    static B1Object pin(B1Object obj) {
        if (obj != null) obj.pins++;
        return obj;
    }
    /** Gives up a {@link #pin}: an object whose count went meanwhile is freed now. Returns the throw to raise. */
    static Throwable unpinned(B1RequestContext ctx, B1Object obj, Throwable pending) {
        if (obj == null || --obj.pins > 0 || obj.count > 0) return pending;
        return obj.free(ctx, pending);
    }

    void destruct(B1RequestContext ctx) {
        if (destructed) return;
        destructed = true;
        if (getClass() == B1Object.class && !definition.magic(B1Linkage.MAGIC_DESTRUCT)) return;
        ctx.forget(this);
        if (constructing || ctx.destructorsAborted()) return;
        var destructor = method(ctx,"__destruct");
        if (destructor != null) {
            count++;
            // zend_objects_destroy_object saves and clears EG(exception) around __destruct: a builtin call's
            // pending throw (its frame's) is not the destructor's, whose PHP code and builtins run as without one
            B1ArgFrame outer = ctx.swapArgFrame(null);
            try { release(ctx, destructor.invoke0(ctx, this)); } finally { ctx.argFrame = outer; count--; }
        }
    }
}
