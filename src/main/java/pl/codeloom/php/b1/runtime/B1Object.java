package pl.codeloom.php.b1.runtime;

import java.util.List;

/** A request-local instance. The registry tracks destructors independently of the JVM garbage collector.
 * Declared properties live in a flat slot array laid out by the class; dynamic ones follow in creation order. A
 * slot holds its value directly, or a B1Ref once it is typed, undefined, or fetched as a place (a reference). */
public non-sealed class B1Object implements B1GcNode {
    private static final Object[] NO_SLOTS = {};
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
    private int count = 1; // NEW owns its result
    /**
     * Running builtins whose callback resolved to this object (zend_fcall_info_cache's uncounted object): see
     * {@link #pin}.
     */
    private int pins;
    boolean inGcRoots;
    int gcSlot = -1;
    private boolean destructed;
    boolean constructing = true;

    B1Object(B1RequestContext ctx,long id, String type, B1RequestContext.ClassDef definition) {
        this.id = id;
        this.type = type;
        this.definition = definition;
        layout = definition.sites();
        int n = layout.names.length;
        Object[] plain = layout.plainDefaults;
        if (plain != null) { slots = n == 0 ? NO_SLOTS : plain.clone(); return; }
        slots = new Object[n];
        for (int i = 0; i < n; i++) {
            var prop = layout.declarations[i];
            if (prop != null && prop.type() == null && prop.initialized()) slots[i] = retain(prop.initial());
            else {
                B1Ref slot = new B1Ref();
                if (prop != null) slot.declare(ctx,definition.name(),layout.names[i],prop);
                slots[i] = slot;
            }
        }
    }

    B1RequestContext.ClassDef definition() { return definition; }
    @HotPath(lookup = true)
    B1Callable method(B1RequestContext ctx, String folded) { return definition.methods().get(folded); }

    private static Object value(Object slot) { return slot instanceof B1Ref ref ? ref.get() : slot; }
    private static boolean defined(Object slot) { return !(slot instanceof B1Ref ref) || ref.defined(); }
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
    private boolean visible(B1RequestContext ctx, int slot) {
        return layout.visibility[slot] == 1 || type.equals(ctx.scope());
    }

    boolean has(String name) { return slot(name) >= 0 || dynamic(name) >= 0; }
    public Object read(String name) {
        int i = slot(name);
        if (i >= 0) return value(slots[i]);
        int d = dynamic(name);
        return d < 0 ? null : value(dynValues[d]);
    }
    boolean accessible(B1RequestContext ctx,String name) {
        int i = slot(name);
        return i < 0 || visible(ctx,i);
    }
    boolean allowDynamicProperties() { return true; }
    boolean magicAccess() { return definition.magicAccess(); }
    /** A declared, visible property's value at a call site (typed ones check initialization), or MISSING. */
    Object readAt(B1RequestContext ctx, String name, int symbol) {
        int i = layout.slotAt(name, symbol);
        if (i < 0 || !visible(ctx, i)) return B1Array.MISSING;
        Object v = slots[i];
        return v instanceof B1Ref ref ? ref.readProperty(ctx) : v;
    }
    /** isset of a declared, visible property at a call site, or MISSING. */
    Object quietAt(B1RequestContext ctx, String name, int symbol) {
        int i = layout.slotAt(name, symbol);
        if (i < 0 || !visible(ctx, i)) return B1Array.MISSING;
        return value(slots[i]);
    }
    /** $obj->name as a place at a call site. */
    public B1Ref propertyAt(B1RequestContext ctx, String name, int symbol) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && visible(ctx, i)) return box(slots, i);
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
        return propertyAt(ctx, name, symbol).increment(ctx, up, prefix);
    }
    /** $obj->name = value at a call site. */
    public void writeAt(B1RequestContext ctx, String name, int symbol, Object value) {
        int i = layout.slotAt(name, symbol);
        if (i >= 0 && visible(ctx, i)) { assign(ctx, slots, i, value); return; }
        write(ctx, name, value);
    }
    /** FETCH_OBJ_R of a declared property visible from the current scope, or MISSING for every other case. */
    Object readVisible(B1RequestContext ctx, String name) {
        int i = slot(name);
        if (i < 0 || !visible(ctx, i)) return B1Array.MISSING;
        Object v = slots[i];
        return v instanceof B1Ref ref ? ref.readProperty(ctx) : v;
    }
    /** FETCH_OBJ_RW: an undefined property is created, then reported. */
    public B1Ref propertyRW(B1RequestContext ctx,String name) {
        boolean existed = has(name) && accessible(ctx,name);
        if (!existed && magicAccess()) throw ctx.unsupported("__get dispatch");
        B1Ref ref = property(ctx,name);
        if (!existed) ctx.diagnostic("Warning","Undefined property: " + definition.name() + "::$" + name);
        return ref;
    }
    /** FETCH_OBJ_UNSET: an existing property, or null. */
    public B1Ref existingProperty(B1RequestContext ctx,String name) {
        if (!has(name)) return null;
        return property(ctx,name);
    }
    private static B1Ref box(Object[] table, int i) {
        Object v = table[i];
        if (v instanceof B1Ref ref) return ref;
        B1Ref ref = new B1Ref();
        ref.adopt(v);
        table[i] = ref;
        return ref;
    }
    public B1Ref property(B1RequestContext ctx,String name) {
        int i = slot(name);
        if (i >= 0) {
            if (!visible(ctx,i)) {
                String modifier = layout.visibility[i] == 2 ? "protected" : "private";
                throw ctx.error("Error","Cannot access " + modifier + " property " + definition.name() + "::$" + name);
            }
            return box(slots, i);
        }
        int d = dynamic(name);
        if (d >= 0) return box(dynValues, d);
        B1Ref created = new B1Ref();
        createDynamic(ctx, name, null, created);
        return created;
    }
    private void createDynamic(B1RequestContext ctx, String name, B1Bytes key, Object value) {
        createDynamic(ctx, name, key, value, false);
    }
    /** The guards (and the deprecation, which can run no PHP code) come first; only then is the value counted. */
    private void createDynamic(B1RequestContext ctx, String name, B1Bytes key, Object value, boolean count) {
        if (!allowDynamicProperties())
            throw ctx.error("Error","Cannot create dynamic property " + definition.name() + "::$" + name);
        // PHP 8.2: user classes without #[AllowDynamicProperties] deprecate creation (stdClass allows it).
        if (definition.declaration() != null && !definition.allowDynamicProperties())
            ctx.diagnostic("Deprecated","Creation of dynamic property " + definition.name() + "::$" + name + " is deprecated");
        addDynamic(name, key, count ? retain(value) : value);
    }
    /**
     * The properties as php-src's property table lists them (zend_get_properties_for): the declared ones in layout
     * order, a protected one's name mangled "\0*\0name" and a private one's "\0Class\0name", then the dynamic
     * ones; name (the key's bytes as ISO-8859-1 chars), raw slot value, ... An undefined declared one isn't there.
     */
    Object[] propertyTable() {
        Object[] table = new Object[(slots.length + dynCount) * 2];
        int n = 0;
        for (int i = 0; i < slots.length; i++) {
            if (!defined(slots[i])) continue;
            String name = new String(layout.keys[i].raw(), java.nio.charset.StandardCharsets.ISO_8859_1);
            int visibility = layout.visibility[i];
            table[n++] = visibility == 1 ? name : visibility == 2 ? "\0*\0" + name : "\0" + new String(
                    definition.name().getBytes(java.nio.charset.StandardCharsets.UTF_8), java.nio.charset.StandardCharsets.ISO_8859_1) + "\0" + name;
            table[n++] = slots[i];
        }
        for (int i = 0; i < dynCount; i++) {
            if (!defined(dynValues[i])) continue;
            table[n++] = new String(dynamicKey(i).raw(), java.nio.charset.StandardCharsets.ISO_8859_1);
            table[n++] = dynValues[i];
        }
        return n == table.length ? table : java.util.Arrays.copyOf(table, n);
    }

    // ---- serialize()'s and unserialize()'s properties by property-table key (B1CoreHost, W3-3b serialize) ----

    /** The declared slot whose property-table key (propertyTable's mangled name) is key, or -1. */
    private int declaredSlot(String key) {
        for (int i = 0; i < slots.length; i++) {
            String name = new String(layout.keys[i].raw(), java.nio.charset.StandardCharsets.ISO_8859_1);
            int visibility = layout.visibility[i];
            String own = visibility == 1 ? name : visibility == 2 ? "\0*\0" + name
                    : "\0" + new String(definition.name().getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            java.nio.charset.StandardCharsets.ISO_8859_1) + "\0" + name;
            if (own.equals(key)) return i;
        }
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
            if (declaration != null && declaration.type() != null) {
                B1Ref slot = (B1Ref) old;
                if (value instanceof B1Ref || slot.reference() && slot.shared())
                    throw ctx.unsupported("unserialize() of a reference into a typed property");
                String type = declaration.type();
                boolean nullable = type.startsWith("?");
                if (!(type.equals("mixed") || value == null && nullable
                        || B1Frame.scalar(ctx, value, nullable ? type.substring(1) : type, true) != null)) {
                    slot.clear(ctx);
                    throw ctx.error("TypeError", "Cannot assign " + ctx.argumentType(value) + " to property "
                            + definition.name() + "::$" + layout.names[i] + " of type " + type);
                }
                Object previous = slot.defined() ? retain(slot.get()) : null;
                slot.setProperty(ctx, value);
                return displaced(previous);
            }
            slots[i] = retain(value);
            return displaced(old);
        }
        int d = dynamicSlot(key);
        if (d >= 0) {
            Object old = dynValues[d];
            dynValues[d] = retain(value);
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
        // Declared names of one layout are distinct, and so are dynamic names; distinct names are distinct
        // array keys. A mix of both builds the indexed array, which merges like PHP's hash would.
        if (slots.length == 0 || dynCount == 0 && layout.distinctNames) return distinctProperties(ctx);
        B1Array result = B1Array.hashed(slots.length + dynCount);
        boolean inScope = type.equals(ctx.scope());
        for (int i = 0; i < slots.length; i++) {
            Object v = slots[i];
            if (v instanceof B1Ref ref) { if (!ref.defined()) continue; v = ref.get(); }
            if (layout.visibility[i] != 1 && !inScope) continue;
            result.put(ctx,layout.keys[i],v);
        }
        for (int i = 0; i < dynCount; i++) {
            Object v = dynValues[i];
            if (v instanceof B1Ref ref) { if (!ref.defined()) continue; v = ref.get(); }
            result.put(ctx,dynamicKey(i),v);
        }
        return result;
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
    private B1Array distinctProperties(B1RequestContext ctx) {
        B1Array result = B1Array.unindexed(slots.length + dynCount);
        boolean inScope = type.equals(ctx.scope());
        for (int i = 0; i < slots.length; i++) {
            Object v = slots[i];
            if (v instanceof B1Ref ref) { if (!ref.defined()) continue; v = ref.get(); }
            if (layout.visibility[i] != 1 && !inScope) continue;
            result.appendDistinct(layout.keys[i].arrayKey(), v);
        }
        for (int i = 0; i < dynCount; i++) {
            Object v = dynValues[i];
            if (v instanceof B1Ref ref) { if (!ref.defined()) continue; v = ref.get(); }
            result.appendDistinct(dynamicKey(i).arrayKey(), v);
        }
        return result;
    }
    void dump(B1RequestContext ctx,B1Dump dump,int depth) {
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
        long count = 0;
        for (Object v : slots) if (defined(v)) count++;
        for (int i = 0; i < dynCount; i++) if (defined(dynValues[i])) count++;
        ctx.echo("object(" + definition.name() + ")#" + id + " (" + count + ") {\n");
        String indent = "  ".repeat(depth + 1);
        for (int i = 0; i < slots.length; i++) {
            String name = layout.names[i];
            Object v = slots[i];
            if (!defined(v) && !definition.properties().containsKey(name)) continue;
            String visibility = switch (layout.visibility[i]) {
                case 2 -> ":protected";
                case 4 -> ":\"" + definition.name() + "\":private";
                default -> "";
            };
            ctx.echo(indent + "[\"" + name + "\"" + visibility + "]=>\n");
            if (defined(v)) dump.value(v,depth+1);
            else ctx.echo(indent + "uninitialized(" + definition.properties().get(name).type() + ")\n");
        }
        for (int i = 0; i < dynCount; i++) {
            if (!defined(dynValues[i])) continue;
            ctx.echo(indent + "[");
            dumpName(ctx, dynamicKey(i).raw());
            ctx.echo("]=>\n");
            dump.value(dynValues[i],depth+1);
        }
        ctx.echo("  ".repeat(depth) + "}\n");
    }
    /**
     * php_object_property_dump's name of a dynamic property: a mangled one (unserialize() makes them) unmangled,
     * as "name":protected or "name":"Class":private; zend_unmangle_property_name's notice for a broken one.
     */
    private static void dumpName(B1RequestContext ctx, byte[] key) {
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
        int i = slot(name);
        if (i >= 0 && visible(ctx,i)) { assign(ctx, slots, i, value); return; }
        if (i < 0) {
            int d = dynamic(name);
            if (d >= 0) { assign(ctx, dynValues, d, value); return; }
        }
        property(ctx,name).setProperty(ctx,value);
    }
    /** $obj->$name = value: the name is any PHP value; a string keeps its bytes as the property's array key. */
    public void writeNamed(B1RequestContext ctx, Object nameValue, Object value) {
        if (nameValue instanceof B1Bytes bytes) {
            int i = layout.slotOf(bytes);
            if (i >= 0 && visible(ctx,i)) { assign(ctx, slots, i, value); return; }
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
        if (i >= 0 && visible(ctx,i)) { assign(ctx, slots, i, value); return; }
        if (i < 0) {
            int d = dynamic(name);
            if (d >= 0) { assign(ctx, dynValues, d, value); return; }
            if (key != null) {
                createDynamic(ctx, name, key, value, true);
                return;
            }
        }
        property(ctx,name).setProperty(ctx,value);
    }
    private static void assign(B1RequestContext ctx, Object[] table, int i, Object value) {
        Object old = table[i];
        if (old instanceof B1Ref ref) { ref.setProperty(ctx, value); return; }
        table[i] = retain(value);
        release(ctx, old);
    }

    /** Scalars (null, int, string, bool, float) are not counted: one type test exits for the common ones. */
    public static Object retain(Object value) {
        if (value != null && !(value instanceof Long) && !(value instanceof B1Bytes)) retainCounted(value);
        return value;
    }
    private static void retainCounted(Object value) {
        if (value instanceof B1Array a) a.retain();
        else if (value instanceof B1Object obj) obj.count++;
        else if (value instanceof B1Ref ref) ref.bind();
        else if (value instanceof B1Closure c) c.retain();
        else if (value instanceof pl.codeloom.php.core.PhpResource r) r.retain();
    }

    public static void release(B1RequestContext ctx, Object value) {
        if (value == null || value instanceof Long || value instanceof B1Bytes || value instanceof Boolean) return;
        releaseSlow(ctx, value);
    }
    private static void releaseSlow(B1RequestContext ctx, Object value) {
        if (value instanceof B1Array a) a.release(ctx);
        else if (value instanceof B1Object obj) obj.drop(ctx);
        else if (value instanceof B1Ref ref) ref.unbind(ctx);
        else if (value instanceof B1Closure c) c.release(ctx);
        else if (!(value instanceof Double || value instanceof String)) releaseOther(ctx, value);
    }
    private static void releaseOther(B1RequestContext ctx, Object value) {
        // zend_list_free at a resource's last reference: its stream closes (B1Resources)
        if (value instanceof pl.codeloom.php.core.PhpResource r) B1Resources.released(ctx, r);
        else if (value instanceof B1Generator.Cursor it) release(ctx,it.generator);
        else if (value instanceof B1Array.Cursor it) it.array.release(ctx);
        else if (value instanceof B1Array.RefCursor it) it.source.unbind(ctx);
        else if (value instanceof java.util.Map<?, ?> map) releaseElements(ctx, map.values());
        else if (value instanceof List<?> list) releaseElements(ctx, list);
    }

    private void drop(B1RequestContext ctx) {
        if (--count < 0) throw new IllegalStateException("negative PHP refcount");
        if (count == 0) {
            if (inGcRoots) ctx.cycles.dropped(ctx,this,0);
            disposeIfUnheld(ctx);
        } else if (!inGcRoots) ctx.cycles.dropped(ctx,this,count);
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
        for (Object v : slots) visit.accept(v);
        for (int i = 0; i < dynCount; i++) visit.accept(dynValues[i]);
    }
    /** A value whose release and detach do nothing. */
    private static boolean uncounted(Object v) {
        return v == null || v instanceof Long || v instanceof B1Bytes || v instanceof Boolean || v instanceof Double;
    }
    void clear(B1RequestContext ctx) {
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
        if (inGcRoots) ctx.cycles.dropped(ctx,this,0);
        if (this instanceof B1InternalObject internal) pending = internal.freeInternal(ctx, pending);
        ctx.releaseObjectId(id);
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
