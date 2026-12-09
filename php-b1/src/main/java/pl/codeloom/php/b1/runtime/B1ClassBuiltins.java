package pl.codeloom.php.b1.runtime;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Zend/zend_builtin_functions.c's class functions and ext/spl's class and autoload functions on B1: the class a
 * value has, its parents, interfaces and traits, what it declares, and the request's autoloaders.
 */
final class B1ClassBuiltins extends B1Module {
    private static final int GET_CLASS = 0, GET_CALLED_CLASS = 1, GET_PARENT_CLASS = 2, CLASS_EXISTS = 3,
            INTERFACE_EXISTS = 4, TRAIT_EXISTS = 5, ENUM_EXISTS = 6, METHOD_EXISTS = 7, PROPERTY_EXISTS = 8, IS_A = 9,
            IS_SUBCLASS_OF = 10, GET_CLASS_METHODS = 11, GET_CLASS_VARS = 12, CLASS_IMPLEMENTS = 13, CLASS_PARENTS = 14,
            CLASS_USES = 15, SPL_AUTOLOAD_REGISTER = 16, SPL_AUTOLOAD_UNREGISTER = 17, SPL_AUTOLOAD_FUNCTIONS = 18,
            SPL_AUTOLOAD_CALL = 19, ITERATOR_TO_ARRAY = 20, ITERATOR_COUNT = 21, ITERATOR_APPLY = 22, CLASS_ALIAS = 23,
            CLONE = 24, GET_DECLARED_CLASSES = 25, GET_DECLARED_INTERFACES = 26, GET_DECLARED_TRAITS = 27;

    static void register(B1BuiltinRegistry.Builder b) {
        B1ClassBuiltins m = new B1ClassBuiltins();
        b.add("get_class", m, GET_CLASS);
        b.add("get_called_class", m, GET_CALLED_CLASS);
        b.add("get_parent_class", m, GET_PARENT_CLASS);
        b.add("clone", m, CLONE);
        b.add("class_alias", m, CLASS_ALIAS);
        b.add("class_exists", m, CLASS_EXISTS);
        b.add("interface_exists", m, INTERFACE_EXISTS);
        b.add("trait_exists", m, TRAIT_EXISTS);
        b.add("enum_exists", m, ENUM_EXISTS);
        b.add("method_exists", m, METHOD_EXISTS);
        b.add("property_exists", m, PROPERTY_EXISTS);
        b.add("is_a", m, IS_A);
        b.add("is_subclass_of", m, IS_SUBCLASS_OF);
        b.add("get_class_methods", m, GET_CLASS_METHODS);
        b.add("get_class_vars", m, GET_CLASS_VARS);
        b.add("class_implements", m, CLASS_IMPLEMENTS);
        b.add("class_parents", m, CLASS_PARENTS);
        b.add("class_uses", m, CLASS_USES);
        b.add("spl_autoload_register", m, SPL_AUTOLOAD_REGISTER);
        b.add("spl_autoload_unregister", m, SPL_AUTOLOAD_UNREGISTER);
        b.add("spl_autoload_functions", m, SPL_AUTOLOAD_FUNCTIONS);
        b.add("spl_autoload_call", m, SPL_AUTOLOAD_CALL);
        b.add("iterator_to_array", m, ITERATOR_TO_ARRAY);
        b.add("iterator_count", m, ITERATOR_COUNT);
        b.add("iterator_apply", m, ITERATOR_APPLY);
        b.add("get_declared_classes", m, GET_DECLARED_CLASSES);
        b.add("get_declared_interfaces", m, GET_DECLARED_INTERFACES);
        b.add("get_declared_traits", m, GET_DECLARED_TRAITS);
    }

    // ------------------------------------------------------------------ ext/spl's iterator functions

    /** A Traversable argument's foreach cursor (B1IteratorCursor.of); the caller releases it. */
    private static Object cursor(B1RequestContext ctx, B1Builtin fn, Object value, String type) {
        if (value instanceof B1Object obj && ctx.instanceOf(obj, "traversable")) return B1IteratorCursor.of(ctx, obj);
        throw typeError(ctx, fn, 0, type, value);
    }
    /** iterator_to_array(): the elements in iteration order, by their keys or (preserve_keys false) appended. */
    private static Object iteratorToArray(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        boolean preserve = bool(ctx, fn, args, 1, true);
        if (args[0] instanceof B1Array array) {
            if (preserve) return out(array);
            B1Array values = new B1Array(array.size());
            for (int i = 0; i < array.size(); i++) values.append(ctx, B1ArrayBuiltins.elementValue(array, i));
            return values;
        }
        Object it = cursor(ctx, fn, args[0], "Traversable|array");
        B1Array result = new B1Array(0);
        Throwable pending = null;
        try {
            for (Object value = B1Frame.nextValue(ctx, it); value != B1Frame.UNDEF; value = B1Frame.nextValue(ctx, it)) {
                if (preserve) result.put(ctx, ctx.arrayKey(B1Frame.currentKey(ctx, it)), value);
                else result.append(ctx, value);
            }
        } catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(ctx, it, pending);
        if (pending != null) throw abandon(ctx, result, pending);
        return result;
    }
    /** iterator_count() and iterator_apply(): the steps taken; apply stops once the callback returns false. */
    private static Object iterate(B1RequestContext ctx, B1Builtin fn, Object[] args, boolean apply) {
        if (!apply && args[0] instanceof B1Array array) return (long) array.size();
        Checked target = null;
        Object[] callArgs = null;
        if (apply) {
            target = checked(ctx, fn, args[1], 1, false);
            if (has(args, 2) && args[2] != null) {
                if (!(args[2] instanceof B1Array list)) {
                    B1Module.unpinned(ctx, target, null);
                    throw typeError(ctx, fn, 2, "?array", args[2]);
                }
                callArgs = new Object[list.size()];
                for (int i = 0; i < list.size(); i++) callArgs[i] = B1ArrayBuiltins.elementValue(list, i);
            } else callArgs = new Object[0];
        }
        Object it;
        try { it = cursor(ctx, fn, args[0], apply ? "Traversable" : "Traversable|array"); }
        catch (Throwable ex) { B1Thrown.propagate(B1Module.unpinned(ctx, target, ex)); return null; }
        long count = 0;
        Throwable pending = null;
        try {
            while (B1IteratorCursor.skip(ctx, it)) {
                count++;
                if (!apply) continue;
                Object r = target.call(ctx, callArgs);
                boolean more;
                try { more = B1RequestContext.truth(r instanceof B1Ref ref ? ref.get() : r); }
                finally { B1Object.release(ctx, r); }
                if (!more) break;
            }
        } catch (Throwable ex) { pending = ex; }
        pending = B1Thrown.released(ctx, it, pending);
        pending = B1Module.unpinned(ctx, target, pending);
        B1Thrown.propagate(pending);
        return count;
    }

    private static String name(B1RequestContext ctx, B1Builtin fn, Object value, int index) {
        return B1Bytes.of(str(ctx, fn, value, index)).toString();
    }
    /** A class name as the functions take it: a leading backslash is not part of it. */
    private static String className(String name) { return name.startsWith("\\") ? name.substring(1) : name; }

    /** An object's class, or a class name's (autoloaded when autoload), or null for an unknown name. */
    private static B1RequestContext.ClassDef classOf(B1RequestContext ctx, Object value, boolean autoload) {
        if (value instanceof B1Object obj) return obj.definition();
        if (value instanceof B1Bytes || value instanceof String)
            return ctx.classRuntime.lookup(className(value.toString()), autoload);
        return null;
    }
    private static B1Thrown notValidClass(B1RequestContext ctx, B1Builtin fn, int index, Object value) {
        return ctx.error("TypeError", fn.name + "(): Argument #" + (index + 1) + " ($" + fn.paramName(index)
                + ") must be an object or a valid class name, " + ctx.typeName(value) + " given");
    }

    @Override protected Object run1(B1RequestContext ctx, B1Builtin fn, Object a) {
        return switch (fn.id) {
            case GET_CLASS -> {
                if (a instanceof B1Object obj) yield obj.definition().nameBytes();
                if (a instanceof B1Closure) yield ascii("Closure");
                throw typeError(ctx, fn, 0, "object", a);
            }
            case CLASS_EXISTS, INTERFACE_EXISTS, TRAIT_EXISTS, ENUM_EXISTS ->
                    classExists(ctx, fn, className(name(ctx, fn, a, 0)), true);
            case CLASS_IMPLEMENTS, CLASS_PARENTS, CLASS_USES -> classHierarchy(ctx, fn, a, true);
            default -> super.run1(ctx, fn, a);
        };
    }

    @Override protected Object run2(B1RequestContext ctx, B1Builtin fn, Object a, Object b) {
        return switch (fn.id) {
            case CLASS_EXISTS, INTERFACE_EXISTS, TRAIT_EXISTS, ENUM_EXISTS -> {
                String name = className(name(ctx, fn, a, 0));
                yield classExists(ctx, fn, name, b == B1Callable.OMITTED || bool(ctx, fn, b, 1));
            }
            case CLASS_IMPLEMENTS, CLASS_PARENTS, CLASS_USES ->
                    classHierarchy(ctx, fn, a, b == B1Callable.OMITTED || bool(ctx, fn, b, 1));
            case METHOD_EXISTS -> methodExists(ctx, fn, a, b);
            case PROPERTY_EXISTS -> propertyExists(ctx, fn, a, b);
            case IS_A, IS_SUBCLASS_OF ->
                    isAOrSubclass(ctx, fn, a, className(name(ctx, fn, b, 1)), fn.id == IS_SUBCLASS_OF);
            default -> super.run2(ctx, fn, a, b);
        };
    }

    private static boolean classExists(B1RequestContext ctx, B1Builtin fn, String name, boolean autoload) {
        B1RequestContext.ClassDef cls = ctx.classRuntime.lookup(name, autoload);
        if (cls == null) return false;
        return switch (fn.id) {
            case CLASS_EXISTS -> !cls.isInterface() && !cls.isTrait();
            case INTERFACE_EXISTS -> cls.isInterface();
            case TRAIT_EXISTS -> cls.isTrait();
            case ENUM_EXISTS -> cls.isEnum();
            default -> false;
        };
    }

    private static boolean methodExists(B1RequestContext ctx, B1Builtin fn, Object target, Object methodArg) {
        String method = ctx.folded(name(ctx, fn, methodArg, 1));
        if (target instanceof B1Closure) return method.equals("__invoke") || method.equals("bind")
                || method.equals("bindto") || method.equals("call") || method.equals("fromcallable");
        if (!(target instanceof B1Object || target instanceof B1Bytes || target instanceof String))
            throw typeError(ctx, fn, 0, "object|string", target);
        B1RequestContext.ClassDef cls = classOf(ctx, target, true);
        if (cls == null) return false;
        B1Callable found = cls.method(ctx, method);
        if (found != null) {
            // a parent's private method counts on an object, not on its class name
            return target instanceof B1Object || found.visibility != 4 || cls.lower().equals(found.scope);
        }
        return cls.link().abstracts.containsKey(method);
    }

    private static boolean propertyExists(B1RequestContext ctx, B1Builtin fn, Object target, Object propArg) {
        String property = name(ctx, fn, propArg, 1);
        if (target instanceof B1IncompleteObject incomplete) return incomplete.exists(ctx);
        if (!(target instanceof B1Object || target instanceof B1Bytes || target instanceof String))
            throw typeError(ctx, fn, 0, "object|string", target);
        B1RequestContext.ClassDef cls = classOf(ctx, target, true);
        if (cls == null) return false;
        if (declares(cls, property)) return true;
        return target instanceof B1Object obj && obj.exists(ctx, property);
    }

    private static boolean isAOrSubclass(B1RequestContext ctx, B1Builtin fn, Object target, String cls, boolean allowString) {
        if (target instanceof B1Closure) {
            String lower = ctx.folded(cls);
            return fn.id == IS_A && lower.equals("closure");
        }
        B1RequestContext.ClassDef own;
        if (target instanceof B1Object obj) own = obj.definition();
        else if (allowString && (target instanceof B1Bytes || target instanceof String)) {
            own = ctx.classRuntime.lookup(className(target.toString()), true);
            if (own == null) return false;
        } else return false;
        if (fn.id == IS_A && own.name().equals(cls)) return true;
        B1RequestContext.ClassDef other = ctx.classRuntime.lookup(cls, false);
        if (other == null) return false;
        if (fn.id == IS_SUBCLASS_OF && own == other) return false;
        return own.isA(other);
    }

    private static Object classHierarchy(B1RequestContext ctx, B1Builtin fn, Object target, boolean autoload) {
        if (!(target instanceof B1Object || target instanceof B1Bytes || target instanceof String))
            throw typeError(ctx, fn, 0, "object|string", target);
        B1RequestContext.ClassDef cls = classOf(ctx, target, autoload);
        if (cls == null) {
            ctx.diagnostic("Warning", fn.name + "(): Class " + target + " does not exist"
                    + (autoload ? " and could not be loaded" : ""));
            return Boolean.FALSE;
        }
        return switch (fn.id) {
            case CLASS_IMPLEMENTS -> cls.link().implementsArray(ctx);
            case CLASS_PARENTS -> cls.link().parentsArray(ctx);
            default -> cls.link().usesArray(ctx);
        };
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            case CLONE -> {
                B1Array changes = has(args, 1) ? arr(ctx, fn, args[1], 1) : null;
                Object copy = ctx.cloneValue(args[0]);
                if (changes != null && changes.size() > 0) {
                    if (copy instanceof B1Closure) throw abandon(ctx, copy, ctx.error("Error",
                                "Cannot create dynamic property Closure::$" + changes.keyAt(0)));
                    B1Object object = (B1Object) copy;
                    object.setReinitable(true);
                    try {
                        for (int i = 0; i < changes.size(); i++)
                            object.write(ctx, changes.keyAt(i).toString(), changes.valueAt(i));
                    } catch (Throwable ex) { throw abandon(ctx, copy, ex); }
                    finally { object.setReinitable(false); }
                }
                yield copy;
            }
            case CLASS_ALIAS -> {
                String original = className(name(ctx, fn, args[0], 0)), alias = className(name(ctx, fn, args[1], 1));
                B1RequestContext.ClassDef cls = ctx.classRuntime.lookup(original, bool(ctx, fn, args, 2, true));
                if (cls == null) {
                    ctx.diagnostic("Warning", "Class \"" + original + "\" not found");
                    yield false;
                }
                yield ctx.aliasClass(cls, alias);
            }
            case ITERATOR_TO_ARRAY -> iteratorToArray(ctx, fn, args);
            case ITERATOR_COUNT -> iterate(ctx, fn, args, false);
            case ITERATOR_APPLY -> iterate(ctx, fn, args, true);
            case GET_CLASS -> {
                if (!has(args, 0)) {
                    ctx.diagnostic("Deprecated", "Calling " + fn.name + "() without arguments is deprecated");
                    String scope = ctx.scope();
                    if (scope == null) throw ctx.error("Error", "get_class() without arguments must be called from within a class");
                    yield ctx.classDefinition(scope).nameBytes();
                }
                if (args[0] instanceof B1Object obj) yield obj.definition().nameBytes();
                if (args[0] instanceof B1Closure) yield ascii("Closure");
                throw typeError(ctx, fn, 0, "object", args[0]);
            }
            case GET_CALLED_CLASS -> {
                B1RequestContext.ClassDef called = ctx.classRuntime.calledOrNull();
                if (called == null) {
                    ctx.diagnostic("Warning", "get_called_class() called from outside a class");
                    yield Boolean.FALSE;
                }
                yield called.nameBytes();
            }
            case GET_PARENT_CLASS -> {
                B1RequestContext.ClassDef cls;
                if (!has(args, 0)) {
                    ctx.diagnostic("Deprecated", "Calling " + fn.name + "() without arguments is deprecated");
                    String scope = ctx.scope();
                    cls = scope == null ? null : ctx.classDefinition(scope);
                } else {
                    if (!(args[0] instanceof B1Object || args[0] instanceof B1Bytes || args[0] instanceof String))
                        throw typeError(ctx, fn, 0, "object|string", args[0]);
                    cls = classOf(ctx, args[0], true);
                    if (cls == null) throw notValidClass(ctx, fn, 0, args[0]);
                }
                yield cls == null || cls.parent() == null ? Boolean.FALSE : cls.parent().nameBytes();
            }
            case CLASS_EXISTS, INTERFACE_EXISTS, TRAIT_EXISTS, ENUM_EXISTS -> {
                String name = className(name(ctx, fn, args[0], 0));
                yield classExists(ctx, fn, name, !has(args, 1) || bool(ctx, fn, args[1], 1));
            }
            case METHOD_EXISTS -> methodExists(ctx, fn, args[0], args[1]);
            case PROPERTY_EXISTS -> propertyExists(ctx, fn, args[0], args[1]);
            case IS_A, IS_SUBCLASS_OF -> {
                String cls = className(name(ctx, fn, args[1], 1));
                yield isAOrSubclass(ctx, fn, args[0], cls, has(args, 2) ? bool(ctx, fn, args[2], 2) : fn.id == IS_SUBCLASS_OF);
            }
            case GET_DECLARED_CLASSES, GET_DECLARED_INTERFACES, GET_DECLARED_TRAITS -> declaredOfKind(ctx, fn.id);
            case GET_CLASS_METHODS -> {
                Object target = args[0];
                if (!(target instanceof B1Object || target instanceof B1Bytes || target instanceof String))
                    throw typeError(ctx, fn, 0, "object|string", target);
                B1RequestContext.ClassDef cls = classOf(ctx, target, true);
                if (cls == null) throw notValidClass(ctx, fn, 0, target);
                String scope = ctx.scope();
                B1Array result = new B1Array(cls.link().methodNames.size());
                for (Map.Entry<String, String> e : cls.link().methodNames.entrySet()) {
                    if (e.getKey().startsWith("$")) continue; // a property hook is no method of the class
                    B1Callable m = cls.method(ctx, e.getKey());
                    if (m != null) {
                        if (m.visibility == 1 || scope != null && (m.visibility == 2
                                ? ctx.classRuntime.visibleFrom(2, m.root(), scope) : scope.equals(m.scope)))
                            result.append(ctx, ascii(e.getValue()));
                        continue;
                    }
                    B1Linkage.Abstract abs = cls.link().abstracts.get(e.getKey());
                    if (abs == null) continue;
                    int vis = abs.flags() & 7;
                    String owner = pl.codeloom.php.ir.AsciiCase.lower(abs.ownerName());
                    if (vis <= 1 || scope != null && (vis == 2
                            ? ctx.classRuntime.visibleFrom(2, owner, scope) : scope.equals(owner)))
                        result.append(ctx, ascii(e.getValue()));
                }
                yield result;
            }
            case GET_CLASS_VARS -> {
                B1RequestContext.ClassDef cls = ctx.classRuntime.lookup(className(name(ctx, fn, args[0], 0)), true);
                yield cls == null ? Boolean.FALSE : classVars(ctx, cls);
            }
            case CLASS_IMPLEMENTS, CLASS_PARENTS, CLASS_USES ->
                    classHierarchy(ctx, fn, args[0], !has(args, 1) || bool(ctx, fn, args[1], 1));
            case SPL_AUTOLOAD_REGISTER -> register(ctx, fn, args);
            case SPL_AUTOLOAD_UNREGISTER -> {
                B1BoundCallable bound = B1BoundCallable.resolved(ctx, fn, args[0], 0, false);
                if (bound == null) B1ArrayBuiltins.callback(ctx, fn, args[0], 0, false);
                Object callback = bound != null ? bound : args[0];
                try {
                    List<Object> loaders = ctx.classRuntime.autoloaders;
                    for (int i = 0; i < loaders.size(); i++) {
                        if (sameLoader(ctx, loaders.get(i), callback)) {
                            Object removed = loaders.remove(i);
                            B1Object.release(ctx, removed);
                            yield true;
                        }
                    }
                    yield false;
                } finally { B1Object.release(ctx, bound); }
            }
            case SPL_AUTOLOAD_FUNCTIONS -> {
                List<Object> loaders = ctx.classRuntime.autoloaders;
                B1Array result = new B1Array(loaders.size());
                for (Object loader : loaders) {
                    Object shown = shownLoader(ctx, loader);
                    result.append(ctx, shown);
                    B1Object.release(ctx, shown);
                }
                yield result;
            }
            case SPL_AUTOLOAD_CALL -> {
                ctx.classRuntime.lookup(className(name(ctx, fn, args[0], 0)), true);
                yield null;
            }
            default -> throw new IllegalStateException(fn.name);
        };
    }

    /** properties_info has the name (a parent's private property is not the class's). */
    private static boolean declares(B1RequestContext.ClassDef cls, String property) {
        if (cls.isA("dateperiod")) {
            switch (property) {
                case "start", "current", "end", "interval", "recurrences", "include_start_date", "include_end_date":
                    return true;
                default:
                    break;
            }
        }
        B1RequestContext.Property stat = cls.properties().get(property);
        if (stat != null && stat.isStatic()) return stat.visibility() != 4 || stat.owner() == null || stat.owner().equals(cls.lower());
        B1RequestContext.MethodSites sites = cls.sites();
        int slot = sites.slotOf(property);
        if (slot < 0) return false;
        String owner = sites.owners[slot];
        return sites.visibility[slot] != 4 || owner == null || owner.equals(cls.lower());
    }

    /** get_class_vars: the defaults of the instance properties, then the static ones' values, visible from the
     * calling scope, in properties_info order (the class's own, then the inherited ones). */
    private static B1Array classVars(B1RequestContext ctx, B1RequestContext.ClassDef cls) {
        Map<String, B1RequestContext.Property> ordered = new LinkedHashMap<>();
        collect(cls, ordered);
        String scope = ctx.scope();
        B1Array result = new B1Array(ordered.size());
        for (int pass = 0; pass < 2; pass++) {
            for (Map.Entry<String, B1RequestContext.Property> e : ordered.entrySet()) {
                B1RequestContext.Property p = e.getValue();
                if (p.isStatic() != (pass == 1)) continue;
                String owner = p.owner() == null ? cls.lower() : p.owner();
                if (p.visibility() == 4 && !owner.equals(scope)
                        || p.visibility() == 2 && !ctx.classRuntime.visibleFrom(2, owner, scope)) continue;
                // the declared defaults, a static property's too (default_static_members_table)
                if (!p.initialized()) continue;
                result.put(ctx, ascii(e.getKey()), ctx.classRuntime.propertyDefault(p.initial()));
            }
        }
        return result;
    }
    private static void collect(B1RequestContext.ClassDef cls, Map<String, B1RequestContext.Property> ordered) {
        B1ClassDecl decl = cls.link().decl;
        if (decl != null) {
            for (B1ClassDecl.Prop p : decl.props)
                ordered.putIfAbsent(p.name(), new B1RequestContext.Property(p.type(), p.isStatic(), p.initialized(),
                        p.initial(), decl.lower, p.visibility()));
            // trait properties: declared on the class at link time, after the class's own and before inherited ones
            B1RequestContext.MethodSites sites = cls.sites();
            for (int i = 0; i < sites.names.length; i++)
                if (sites.declarations[i] != null && cls.lower().equals(sites.owners[i]))
                    ordered.putIfAbsent(sites.names[i], sites.declarations[i]);
            for (Map.Entry<String, B1RequestContext.Property> e : cls.properties().entrySet())
                if (e.getValue().isStatic() && cls.lower().equals(e.getValue().owner()))
                    ordered.putIfAbsent(e.getKey(), e.getValue());
        } else {
            B1RequestContext.MethodSites sites = cls.sites();
            for (int i = 0; i < sites.names.length; i++)
                if (sites.declarations[i] != null) ordered.putIfAbsent(sites.names[i], sites.declarations[i]);
        }
        if (cls.parent() != null) {
            Map<String, B1RequestContext.Property> inherited = new LinkedHashMap<>();
            collect(cls.parent(), inherited);
            for (Map.Entry<String, B1RequestContext.Property> e : inherited.entrySet()) ordered.putIfAbsent(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, B1RequestContext.Property> e : cls.properties().entrySet())
            if (e.getValue().isStatic()) ordered.putIfAbsent(e.getKey(), e.getValue());
    }

    private static B1Array declaredOfKind(B1RequestContext ctx, int id) {
        B1Array names = new B1Array(0);
        for (Map.Entry<String, B1RequestContext.ClassDef> e : ctx.classes.entrySet()) {
            B1RequestContext.ClassDef cls = e.getValue();
            if (!e.getKey().equals(cls.lower())) continue; // skip class_alias entries
            boolean match = switch (id) {
                case GET_DECLARED_CLASSES -> !cls.isInterface() && !cls.isTrait();
                case GET_DECLARED_INTERFACES -> cls.isInterface();
                case GET_DECLARED_TRAITS -> cls.isTrait();
                default -> false;
            };
            if (match) names.append(ctx, B1Bytes.ofUtf8(cls.name()));
        }
        return names;
    }

    /** spl_autoload_register: a loader joins the list once (at its front when prepended); it is held. */
    private static Object register(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        Object callback = has(args, 0) ? args[0] : null;
        if (callback == null) throw ctx.unsupported("spl_autoload_register() without a callback (spl_autoload)");
        // autoload_func_info keeps the fcall_info_cache: a relative callable stays resolved
        B1BoundCallable bound = B1BoundCallable.resolved(ctx, fn, callback, 0, true);
        if (bound == null) B1ArrayBuiltins.callback(ctx, fn, callback, 0, true);
        else callback = bound;
        try {
            if (has(args, 1) && !bool(ctx, fn, args[1], 1))
                ctx.diagnostic("Notice", "spl_autoload_register(): Argument #2 ($do_throw) has been ignored, "
                        + "spl_autoload_register() will always throw");
            boolean prepend = has(args, 2) && bool(ctx, fn, args[2], 2);
            List<Object> loaders = ctx.classRuntime.autoloaders;
            for (Object loader : loaders) if (sameLoader(ctx, loader, callback)) return true;
            B1Object.retain(callback);
            if (prepend) loaders.addFirst(callback); else loaders.add(callback);
            return true;
        } finally { B1Object.release(ctx, bound); }
    }
    /** autoload_func_info_equals: the same function, bound to the same object (or closure). */
    private static boolean sameLoader(B1RequestContext ctx, Object a, Object b) {
        if (a instanceof B1Closure || b instanceof B1Closure) return a == b;
        B1Callable fa = ctx.callable(a), fb = ctx.callable(b);
        return B1Callable.same(unwrapped(fa), unwrapped(fb)) && ctx.receiver(a) == ctx.receiver(b);
    }
    private static B1Callable unwrapped(B1Callable fn) { return fn instanceof B1CalledCallable c ? c.target() : fn; }
    /** spl_autoload_functions' entry: a closure, [object or class, method] for a method, else the function name. */
    private static Object shownLoader(B1RequestContext ctx, Object loader) {
        if (loader instanceof B1Closure) { B1Object.retain(loader); return loader; }
        B1Callable fn = ctx.callable(loader);
        String display = fn.display == null ? loader.toString() : fn.display;
        int separator = display.indexOf("::");
        if (fn.scope == null || separator < 0) return ascii(display);
        B1Array pair = new B1Array(2);
        B1Object self = ctx.receiver(loader);
        if (self != null) pair.append(ctx, self);
        else pair.append(ctx, ascii(display.substring(0, separator)));
        pair.append(ctx, ascii(display.substring(separator + 2)));
        return pair;
    }
}
