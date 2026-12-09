package pl.codeloom.php.b1.runtime;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * An immutable template of the full PHP value graph captured after a bootstrap script: classes, functions, constants,
 * globals, static properties, static variables, included files, ini settings, error/exception handlers, autoloaders,
 * shutdown functions, and every reachable {@link B1Object}, {@link B1Closure}, {@link B1Ref} and {@link B1Array}.
 * Pure-scalar arrays are shared frozen (zero per-request allocation); mutable graph nodes are cloned per request via
 * a two-pass allocate/fill pattern that handles cycles.
 *
 * <p>The snapshot is thread-safe and immutable: concurrent workers each call {@link #restore} to get an isolated
 * per-request copy of the full graph.
 */
public final class B1BootstrapSnapshot {

    // ------------------------------------------------------------------ edge encoding

    private enum Kind { OBJECT, CLOSURE, REF, ARRAY }

    private record Slot(Kind kind, int index) {}

    private static final Object UNDEF_SENTINEL = new Object();
    private static final Object UNSET_SENTINEL = new Object();

    private static Object resolve(Object encoded, B1Object[] objects, B1Closure[] closures, B1Ref[] refs, B1Array[] arrays) {
        if (encoded instanceof Slot slot) {
            return switch (slot.kind()) {
                case OBJECT -> objects[slot.index()];
                case CLOSURE -> closures[slot.index()];
                case REF -> refs[slot.index()];
                case ARRAY -> arrays[slot.index()];
            };
        }
        return encoded;
    }

    // ------------------------------------------------------------------ plans (concrete records, no interface dispatch — B1-03)

    // -- B1Object plan

    private record ObjectPlan(String type, String classLower, Object[] encodedSlots,
                              String[] dynNames, Object[] encodedDynValues, boolean hasDestructor,
                              boolean isInternalDate, boolean isInternalNull, boolean isEnum) {
        B1Object allocate(B1RequestContext ctx) {
            B1RequestContext.ClassDef def = ctx.classDefinition(classLower);
            B1Object obj;
            if (isInternalDate || isInternalNull) {
                obj = new B1InternalObject(ctx, ctx.acquireObjectId(), type, def, null);
            } else {
                obj = new B1Object(ctx, ctx.acquireObjectId(), type, def);
            }
            obj.constructing = false;
            if (hasDestructor) ctx.track(obj);
            return obj;
        }

        void fill(B1Object obj, B1RequestContext ctx, B1Object[] objects, B1Closure[] closures,
                                   B1Ref[] refs, B1Array[] arrays) {
            for (int i = 0; i < encodedSlots.length; i++) {
                Object encoded = encodedSlots[i];
                if (encoded == B1Object.UNINIT) continue;
                if (encoded == UNSET_SENTINEL) {
                    Object existing = obj.slots[i];
                    if (existing instanceof B1Ref ref) {
                        ref.markUnset();
                    }
                    continue;
                }
                if (encoded == UNDEF_SENTINEL) continue;
                Object resolved = resolve(encoded, objects, closures, refs, arrays);
                Object existing = obj.slots[i];
                if (existing instanceof B1Ref ref) {
                    if (resolved instanceof B1Ref resolvedRef) {
                        ref.unbind(ctx);
                        resolvedRef.bind();
                        obj.slots[i] = resolvedRef;
                    } else {
                        ref.setSerializedProperty(ctx, resolved);
                    }
                } else {
                    B1Object.retain(resolved);
                    B1Object.release(ctx, existing);
                    obj.slots[i] = resolved;
                }
            }
            if (dynNames != null) {
                for (int i = 0; i < dynNames.length; i++) {
                    Object resolved = resolve(encodedDynValues[i], objects, closures, refs, arrays);
                    B1Object.retain(resolved);
                    obj.addDynamic(dynNames[i], null, resolved);
                }
            }
            obj.markCounted();
        }
    }

    // -- B1DateState template for restoring DateTime/DateTimeImmutable/DateTimeZone/DateInterval
    private record DateTemplate(B1DateState state) {
        B1DateState copyState(B1RequestContext ctx) { return state.copyState(ctx); }
    }

    // -- B1Closure plan

    private record ClosurePlan(B1Callable body, Object encodedSelf, String scope,
                               String calledLower, boolean fake, int captureCount,
                               Object[] encodedCaptures, Map<String, Object> encodedStatics) {
        B1Closure allocate(B1RequestContext ctx) {
            return B1Closure.shell(ctx, captureCount);
        }

        void fill(B1Closure closure, B1RequestContext ctx, B1Object[] objects, B1Closure[] closures,
                                   B1Ref[] refs, B1Array[] arrays) {
            B1Object self = encodedSelf == null ? null : (B1Object) resolve(encodedSelf, objects, closures, refs, arrays);
            B1RequestContext.ClassDef called = calledLower == null ? null : ctx.classDefinition(calledLower);
            closure.fillFrom(body, self, scope, called, fake);
            if (encodedCaptures != null) {
                for (int i = 0; i < encodedCaptures.length; i++) {
                    Object enc = encodedCaptures[i];
                    if (enc == UNDEF_SENTINEL) continue;
                    Object resolved = resolve(enc, objects, closures, refs, arrays);
                    closure.capture(i, resolved);
                }
            }
            if (encodedStatics != null) {
                encodedStatics.forEach((name, encoded) -> {
                    Object resolved = resolve(encoded, objects, closures, refs, arrays);
                    B1Ref slot = new B1Ref();
                    if (resolved instanceof B1Ref ref) {
                        ref.bind();
                        closure.statics().put(name, ref);
                    } else {
                        slot.set(ctx, resolved);
                        closure.statics().put(name, slot);
                    }
                });
            }
        }
    }

    // -- B1Ref plan

    private record RefPlan(Object encodedValue, boolean defined, boolean reference, boolean unset,
                           String declType, String declProperty, String declScope, String declRootScope,
                           boolean declReadonly, int declSetVisibility, String reflectionIdentity) {
        B1Ref allocate(B1RequestContext ctx) { return new B1Ref(); }

        void fill(B1Ref ref, B1RequestContext ctx, B1Object[] objects, B1Closure[] closures,
                                   B1Ref[] refs, B1Array[] arrays) {
            if (declType != null || declProperty != null) {
                ref.typedAs(new B1Ref.Decl(declType, declProperty, declScope, declRootScope, declReadonly, declSetVisibility));
            }
            if (reflectionIdentity != null) ref.reflectionIdentity(reflectionIdentity);
            if (unset) {
                ref.markUnset();
            } else if (defined) {
                Object resolved = resolve(encodedValue, objects, closures, refs, arrays);
                ref.setSerializedProperty(ctx, resolved);
                if (reference) ref.markReference(ctx);
            }
        }
    }

    // -- B1Array plan (mutable arrays that contain graph nodes)

    private record ArrayPlan(Object[] encodedKeys, Object[] encodedValues, long[] longValues, double[] doubleValues,
                             long nextKey, int size, int cursor, boolean holes) {
        B1Array allocate(B1RequestContext ctx) { return new B1Array(size); }

        void fill(B1Array array, B1RequestContext ctx, B1Object[] objects, B1Closure[] closures,
                                   B1Ref[] refs, B1Array[] arrays) {
            if (longValues != null) {
                array.restorePackedLongs(longValues.clone(), size, nextKey);
                return;
            }
            if (doubleValues != null) {
                array.restorePackedDoubles(doubleValues.clone(), size, nextKey);
                return;
            }
            for (int i = 0; i < size; i++) {
                Object key = encodedKeys == null ? (long) i : encodedKeys[i];
                Object value = resolve(encodedValues[i], objects, closures, refs, arrays);
                array.put(ctx, key, value);
            }
            array.restoreMeta(nextKey, cursor, holes);
        }
    }

    // ------------------------------------------------------------------ snapshot state

    private final List<ObjectPlan> objectPlans;
    private final List<ClosurePlan> closurePlans;
    private final List<RefPlan> refPlans;
    private final List<ArrayPlan> arrayPlans;
    private final Map<Integer, DateTemplate> dateTemplates;
    private final Map<String, Object> globals;
    private final Map<String, Object> staticProps;
    private final Map<String, Map<String, Object>> staticVariables;
    private final Map<String, Object> constants;
    private final Map<String, B1Callable> bootstrapFunctions;
    private final Map<String, B1RequestContext.ClassDef> bootstrapClasses;
    private final Map<String, String> classAliases;
    private final Map<String, B1ClassDecl> anonymousClasses;
    private final Set<String> included;
    private final B1Snapshot.Settings settings;
    private final Object encodedErrorHandler;
    private final long errorHandlerLevels;
    private final List<Object> encodedErrorHandlerStack;
    private final List<Long> errorHandlerStackLevels;
    private final Object encodedExceptionHandler;
    private final List<Object> encodedExceptionHandlerStack;
    private final List<Object> encodedAutoloaders;
    private final pl.codeloom.php.b1.B1Symbols symbols;
    private final long mysqliReportMode;
    private final String[] systemLocales;
    private final boolean libxmlUseInternalErrors;

    final int objectCount, closureCount, refCount, arrayCount, frozenArrayCount;
    final long buildNanos;

    // ------------------------------------------------------------------ builder

    static final class Builder {
        private final IdentityHashMap<Object, Slot> slots = new IdentityHashMap<>();
        private final java.util.ArrayDeque<Object> queue = new java.util.ArrayDeque<>();
        private final int[] counts = new int[Kind.values().length];
        private final IdentityHashMap<B1Array, Boolean> purity = new IdentityHashMap<>();
        private final IdentityHashMap<B1Array, B1Array> pureSnapshots = new IdentityHashMap<>();
        int frozenArrays;

        Object encode(Object value) {
            if (value == null) return null;
            if (value instanceof Long || value instanceof Double || value instanceof Boolean
                    || value instanceof String) return value;
            if (value instanceof B1Bytes bytes) return bytes.sealed();

            if (value == B1Frame.UNDEF) return UNDEF_SENTINEL;

            if (value instanceof B1Ref ref) {
                if (!ref.shared() && !ref.reference()) {
                    if (!ref.defined()) {
                        return ref.wasUnset() ? UNSET_SENTINEL : UNDEF_SENTINEL;
                    }
                    Object inner = ref.get();
                    if (inner == null || inner instanceof Long || inner instanceof Double || inner instanceof Boolean
                            || inner instanceof String || inner instanceof B1Bytes) {
                        return inner instanceof B1Bytes b ? b.sealed() : inner;
                    }
                }
                return slotFor(ref, Kind.REF);
            }

            if (value instanceof B1Array array) {
                if (array.isFrozen() && !array.sharedValues()) return array;
                if (isPureScalar(array)) {
                    B1Array existing = pureSnapshots.get(array);
                    if (existing != null) return existing;
                    IdentityHashMap<B1Array, B1Array> copies = new IdentityHashMap<>();
                    B1Array frozen = array.snapshot(copies);
                    pureSnapshots.putAll(copies);
                    frozenArrays++;
                    return frozen;
                }
                return slotFor(array, Kind.ARRAY);
            }

            if (value instanceof B1Object obj) {
                if (obj instanceof B1InternalObject internal) {
                    Object state = internal.internal();
                    if (state instanceof AutoCloseable)
                        throw new IllegalArgumentException("Cannot freeze: open handle in " + internal.type
                                + " (object #" + internal.id + "). Close or null it in the bootstrap script.");
                    if (state instanceof B1DateState) return slotFor(obj, Kind.OBJECT);
                    if (state == null) return slotFor(obj, Kind.OBJECT);
                    throw new IllegalArgumentException("Cannot freeze: internal state "
                            + state.getClass().getSimpleName() + " in " + internal.type
                            + " (object #" + internal.id + "). The bootstrap script must remove it before freeze.");
                }
                if (obj instanceof B1Fiber) throw new IllegalArgumentException("Cannot freeze: live Fiber (object #" + obj.id + ")");
                if (obj instanceof B1Generator) throw new IllegalArgumentException("Cannot freeze: live Generator (object #" + obj.id + ")");
                return slotFor(obj, Kind.OBJECT);
            }

            if (value instanceof B1Closure) return slotFor(value, Kind.CLOSURE);

            if (value instanceof B1BoundCallable bound) {
                slotFor(bound.self, Kind.OBJECT);
                return slotFor(value, Kind.CLOSURE);
            }

            if (value instanceof pl.codeloom.php.core.PhpResource resource)
                throw new IllegalArgumentException("Cannot freeze: PHP resource " + resource);

            throw new IllegalArgumentException("Cannot freeze value of type " + value.getClass().getSimpleName());
        }

        Object encodeCallable(Object value) {
            if (value == null) return null;
            if (value instanceof B1Bytes bytes) return bytes.sealed();
            if (value instanceof String) return value;
            if (value instanceof B1Closure) return slotFor(value, Kind.CLOSURE);
            if (value instanceof B1Array array) return encode(array);
            if (value instanceof B1BoundCallable bound) {
                slotFor(bound.self, Kind.OBJECT);
                return encode(bound);
            }
            return encode(value);
        }

        private Slot slotFor(Object value, Kind kind) {
            Slot existing = slots.get(value);
            if (existing != null) return existing;
            Slot slot = new Slot(kind, counts[kind.ordinal()]++);
            slots.put(value, slot);
            queue.add(value);
            return slot;
        }

        private boolean isPureScalar(B1Array array) {
            Boolean known = purity.get(array);
            if (known != null) return known;
            IdentityHashMap<B1Array, Boolean> visited = new IdentityHashMap<>();
            boolean result = checkPure(array, visited);
            purity.putAll(visited);
            return result;
        }

        private boolean checkPure(B1Array array, IdentityHashMap<B1Array, Boolean> visited) {
            if (array.isFrozen() && !array.sharedValues()) return true;
            Boolean known = purity.get(array);
            if (known != null) return known;
            if (visited.containsKey(array)) {
                Boolean prev = visited.get(array);
                return prev != null && prev;
            }
            visited.put(array, false);
            if (array.longValues != null || array.doubleValues != null) { visited.put(array, true); return true; }
            for (int i = 0; i < array.size; i++) {
                Object value = array.values[i];
                if (value instanceof B1Ref || value instanceof B1Object || value instanceof B1Closure
                        || value instanceof pl.codeloom.php.core.PhpResource) return false;
                if (value instanceof B1Array nested && !checkPure(nested, visited)) return false;
            }
            visited.put(array, true);
            return true;
        }
    }

    // ------------------------------------------------------------------ capture

    static B1BootstrapSnapshot capture(B1RequestContext ctx) {
        long start = System.nanoTime();
        Builder builder = new Builder();

        // P0-2 fix: evaluate pending statics BEFORE encoding static properties
        for (String lower : List.copyOf(ctx.pendingStatics.keySet())) {
            B1RequestContext.ClassDef cls = ctx.classes.get(lower);
            if (cls != null) ctx.updateStatics(cls);
        }

        Map<String, Object> encodedGlobals = new LinkedHashMap<>();
        ctx.globals.forEach((name, ref) -> {
            if (ref == null || isSuperGlobal(name)) return;
            if (!ref.defined() && !ref.reference() && !ref.shared() && !ref.wasUnset()) return;
            encodedGlobals.put(name, builder.encode(ref));
        });

        Map<String, Object> encodedStatics = new LinkedHashMap<>();
        ctx.staticProperties.forEach((name, ref) -> {
            if (ref != null) encodedStatics.put(name, builder.encode(ref));
        });

        Map<String, Map<String, Object>> encodedStaticVars = new LinkedHashMap<>();
        ctx.forEachBoundStaticVariable((key, slots) -> {
            Map<String, Object> encoded = new LinkedHashMap<>();
            slots.forEach((name, ref) -> {
                if (ref == null) return;
                if (ref.defined()) {
                    encoded.put(name, builder.encode(ref.get()));
                } else if (ref.wasUnset()) {
                    encoded.put(name, UNSET_SENTINEL);
                }
            });
            if (!encoded.isEmpty()) encodedStaticVars.put(key, Collections.unmodifiableMap(encoded));
        });
        ctx.unboundStatics().forEach((key, data) -> {
            if (!encodedStaticVars.containsKey(key)) {
                Map<String, Object> encoded = new LinkedHashMap<>();
                data.forEach((name, value) -> encoded.put(name, builder.encode(value)));
                if (!encoded.isEmpty()) encodedStaticVars.put(key, Collections.unmodifiableMap(encoded));
            }
        });

        Map<String, Object> encodedConstants = new LinkedHashMap<>();
        ctx.constants().forEach((name, value) -> encodedConstants.put(name, builder.encode(value)));

        // P1-3 fix: encode error/exception handlers properly (not via .toString())
        Object encodedErrorHandler = ctx.errorHandler == null ? null : builder.encodeCallable(ctx.errorHandler);
        long errorHandlerLevels = ctx.errorHandlerLevels;
        List<Object> encodedErrorHandlerStack = new ArrayList<>();
        List<Long> errorHandlerStackLevels = new ArrayList<>();
        ctx.forEachErrorHandler((callback, levels) -> {
            encodedErrorHandlerStack.add(callback == null ? null : builder.encodeCallable(callback));
            errorHandlerStackLevels.add(levels);
        });
        Object encodedExceptionHandler = ctx.exceptionHandler == null ? null : builder.encodeCallable(ctx.exceptionHandler);
        List<Object> encodedExceptionHandlerStack = new ArrayList<>();
        ctx.forEachExceptionHandler(handler -> encodedExceptionHandlerStack.add(handler == null ? null : builder.encodeCallable(handler)));

        // P0-6 fix: encode autoloaders
        List<Object> encodedAutoloaders = new ArrayList<>();
        for (Object loader : ctx.classRuntime.autoloaders) {
            encodedAutoloaders.add(builder.encodeCallable(loader));
        }

        Map<String, B1Callable> bootstrapFunctions = new LinkedHashMap<>();
        for (String name : ctx.runtimeFunctions) {
            B1Callable callable = ctx.functions.get(name);
            if (callable != null) bootstrapFunctions.put(name, callable);
        }

        // P1-2 fix: capture ALL non-builtin classes (including aliases and anonymous)
        Map<String, B1RequestContext.ClassDef> bootstrapClasses = new LinkedHashMap<>();
        for (String lower : ctx.runtimeClasses) {
            B1RequestContext.ClassDef def = ctx.classes.get(lower);
            if (def != null) bootstrapClasses.put(lower, def);
        }
        // also capture class_alias entries not in runtimeClasses
        Map<String, String> classAliases = new LinkedHashMap<>();
        ctx.classes.forEach((lower, def) -> {
            if (!bootstrapClasses.containsKey(lower) && !ctx.isBuiltinClass(lower)) {
                bootstrapClasses.put(lower, def);
                classAliases.put(lower, def.lower());
            }
        });

        Map<String, B1ClassDecl> anonymousClassDecls = Map.copyOf(ctx.anonymousClasses);

        Set<String> includedFiles = new LinkedHashSet<>(ctx.includedFiles());

        Map<String, String> iniValues = ctx.iniSnapshot();
        B1Snapshot.Settings settings = new B1Snapshot.Settings(ctx.builtins.baseline(), iniValues,
                encodedExceptionHandler == null && ctx.exceptionHandler == null ? null
                        : ctx.exceptionHandler instanceof B1Bytes b ? b.toString() : null);

        // P1-5: capture symbols
        pl.codeloom.php.b1.B1Symbols symbols = ctx.symbols();

        // P1-6: capture extension settings
        long mysqliReportMode = ctx.builtins.core.mysqli.report;
        String[] systemLocales = ctx.builtins.core.system.localeSnapshot();
        boolean libxmlUseInternalErrors = ctx.builtins.core.libxml.useInternalErrors(null);

        List<ObjectPlan> objectPlans = new ArrayList<>();
        List<ClosurePlan> closurePlans = new ArrayList<>();
        List<RefPlan> refPlans = new ArrayList<>();
        List<ArrayPlan> arrayPlans = new ArrayList<>();

        // P0-3: collect date templates
        Map<Integer, DateTemplate> dateTemplates = new HashMap<>();

        while (!builder.queue.isEmpty()) {
            Object node = builder.queue.remove();
            if (node instanceof B1Object obj) {
                int idx = objectPlans.size();
                ObjectPlan plan = buildObjectPlan(obj, builder);
                objectPlans.add(plan);
                if (obj instanceof B1InternalObject internal && internal.internal() instanceof B1DateState ds) {
                    dateTemplates.put(idx, new DateTemplate(ds.copyState(null)));
                }
            } else if (node instanceof B1Closure closure) closurePlans.add(buildClosurePlan(closure, builder));
            else if (node instanceof B1Ref ref) refPlans.add(buildRefPlan(ref, builder));
            else if (node instanceof B1Array array) arrayPlans.add(buildArrayPlan(array, builder));
            else if (node instanceof B1BoundCallable) closurePlans.add(buildBoundCallablePlan(node, builder));
        }

        long nanos = System.nanoTime() - start;
        return new B1BootstrapSnapshot(objectPlans, closurePlans, refPlans, arrayPlans, dateTemplates,
                encodedGlobals, encodedStatics, encodedStaticVars, encodedConstants,
                bootstrapFunctions, bootstrapClasses, classAliases, anonymousClassDecls, includedFiles, settings,
                encodedErrorHandler, errorHandlerLevels, encodedErrorHandlerStack, errorHandlerStackLevels,
                encodedExceptionHandler, encodedExceptionHandlerStack, encodedAutoloaders,
                symbols, mysqliReportMode, systemLocales, libxmlUseInternalErrors,
                builder.frozenArrays, nanos);
    }

    private static boolean isSuperGlobal(String name) {
        return switch (name) {
            case "_SERVER", "_GET", "_POST", "_COOKIE", "_REQUEST", "_ENV", "_FILES", "_SESSION", "GLOBALS" -> true;
            default -> false;
        };
    }

    private static ObjectPlan buildObjectPlan(B1Object obj, Builder builder) {
        Object[] encodedSlots = new Object[obj.slots.length];
        for (int i = 0; i < obj.slots.length; i++) {
            Object slot = obj.slots[i];
            if (slot == B1Object.UNINIT) {
                encodedSlots[i] = B1Object.UNINIT;
            } else if (slot instanceof B1Ref ref && !ref.defined() && ref.wasUnset()) {
                encodedSlots[i] = UNSET_SENTINEL;
            } else if (slot instanceof B1Ref ref && !ref.defined() && !ref.wasUnset()) {
                encodedSlots[i] = UNDEF_SENTINEL;
            } else {
                encodedSlots[i] = builder.encode(slot);
            }
        }
        String[] dynNames = null;
        Object[] encodedDynValues = null;
        if (obj.dynCount > 0) {
            dynNames = new String[obj.dynCount];
            encodedDynValues = new Object[obj.dynCount];
            for (int i = 0; i < obj.dynCount; i++) {
                dynNames[i] = obj.dynNames[i];
                Object value = obj.dynValues[i];
                encodedDynValues[i] = value instanceof B1Ref ref ? builder.encode(ref) : builder.encode(value);
            }
        }
        boolean hasDestructor = obj.definition.magic(B1Linkage.MAGIC_DESTRUCT);
        boolean isInternalDate = obj instanceof B1InternalObject internal && internal.internal() instanceof B1DateState;
        boolean isInternalNull = obj instanceof B1InternalObject internal2 && internal2.internal() == null;
        boolean isEnum = obj.definition.link() != null && (obj.definition.link().flags & B1Linkage.ENUM) != 0;
        return new ObjectPlan(obj.type, obj.definition.lower(), encodedSlots, dynNames, encodedDynValues,
                hasDestructor, isInternalDate, isInternalNull, isEnum);
    }

    private static ClosurePlan buildClosurePlan(B1Closure closure, Builder builder) {
        Object encodedSelf = closure.self == null ? null : builder.encode(closure.self);
        Object[] encodedCaptures = null;
        int captureCount = closure.captureCount();
        if (captureCount > 0) {
            encodedCaptures = new Object[captureCount];
            for (int i = 0; i < captureCount; i++) {
                Object cap = closure.capture(i);
                encodedCaptures[i] = (cap == B1Frame.UNDEF) ? UNDEF_SENTINEL : builder.encode(cap);
            }
        }
        Map<String, Object> encodedStatics = null;
        java.util.Map<String, B1Ref> liveStatics = closure.liveStatics();
        if (liveStatics != null && !liveStatics.isEmpty()) {
            encodedStatics = new LinkedHashMap<>();
            for (Map.Entry<String, B1Ref> entry : liveStatics.entrySet())
                encodedStatics.put(entry.getKey(), builder.encode(entry.getValue()));
        }
        return new ClosurePlan(closure.body, encodedSelf, closure.scope,
                closure.called == null ? null : closure.called.lower(), closure.fake,
                captureCount, encodedCaptures, encodedStatics);
    }

    private static ClosurePlan buildBoundCallablePlan(Object value, Builder builder) {
        B1BoundCallable bound = (B1BoundCallable) value;
        Object encodedSelf = builder.encode(bound.self);
        return new ClosurePlan(bound.target, encodedSelf, null, null, true, 0, null, null);
    }

    private static RefPlan buildRefPlan(B1Ref ref, Builder builder) {
        B1Ref.Decl decl = ref.decl();
        String declType = null, declProperty = null, declScope = null, declRootScope = null;
        boolean declReadonly = false;
        int declSetVisibility = 0;
        String reflectionIdentity = ref.reflectionIdentity();
        if (decl != null) {
            declType = decl.type;
            declProperty = decl.property;
            declScope = decl.scope;
            declRootScope = decl.rootScope;
            declReadonly = decl.readonly;
            declSetVisibility = decl.setVisibility;
        }
        Object encoded;
        boolean defined = ref.defined();
        boolean unset = ref.wasUnset();
        if (defined) {
            encoded = builder.encode(ref.get());
        } else {
            encoded = null;
        }
        return new RefPlan(encoded, defined, ref.reference(), unset,
                declType, declProperty, declScope, declRootScope, declReadonly, declSetVisibility, reflectionIdentity);
    }

    private static ArrayPlan buildArrayPlan(B1Array array, Builder builder) {
        int size = array.size;
        if (array.longValues != null)
            return new ArrayPlan(null, null, array.longValues.clone(), null, array.next, size, 0, false);
        if (array.doubleValues != null)
            return new ArrayPlan(null, null, null, array.doubleValues.clone(), array.next, size, 0, false);
        Object[] encodedKeys = array.keys == null ? null : new Object[size];
        Object[] encodedValues = new Object[size];
        for (int i = 0; i < size; i++) {
            if (encodedKeys != null) {
                Object k = array.keys[i];
                encodedKeys[i] = k instanceof B1Bytes b ? b.sealedKey() : k;
            }
            encodedValues[i] = builder.encode(array.values[i]);
        }
        return new ArrayPlan(encodedKeys, encodedValues, null, null, array.next, size, array.cursor(), array.hasHoles());
    }

    // ------------------------------------------------------------------ constructor

    private B1BootstrapSnapshot(List<ObjectPlan> objectPlans, List<ClosurePlan> closurePlans,
                                List<RefPlan> refPlans, List<ArrayPlan> arrayPlans,
                                Map<Integer, DateTemplate> dateTemplates,
                                Map<String, Object> globals, Map<String, Object> staticProps,
                                Map<String, Map<String, Object>> staticVariables, Map<String, Object> constants,
                                Map<String, B1Callable> bootstrapFunctions, Map<String, B1RequestContext.ClassDef> bootstrapClasses,
                                Map<String, String> classAliases, Map<String, B1ClassDecl> anonymousClasses,
                                Set<String> included, B1Snapshot.Settings settings,
                                Object encodedErrorHandler, long errorHandlerLevels,
                                List<Object> encodedErrorHandlerStack, List<Long> errorHandlerStackLevels,
                                Object encodedExceptionHandler, List<Object> encodedExceptionHandlerStack,
                                List<Object> encodedAutoloaders,
                                pl.codeloom.php.b1.B1Symbols symbols,
                                long mysqliReportMode, String[] systemLocales, boolean libxmlUseInternalErrors,
                                int frozenArrayCount, long buildNanos) {
        this.objectPlans = List.copyOf(objectPlans);
        this.closurePlans = List.copyOf(closurePlans);
        this.refPlans = List.copyOf(refPlans);
        this.arrayPlans = List.copyOf(arrayPlans);
        this.dateTemplates = Map.copyOf(dateTemplates);
        this.globals = Collections.unmodifiableMap(globals);
        this.staticProps = Collections.unmodifiableMap(staticProps);
        this.staticVariables = Collections.unmodifiableMap(staticVariables);
        this.constants = Collections.unmodifiableMap(constants);
        this.bootstrapFunctions = Map.copyOf(bootstrapFunctions);
        this.bootstrapClasses = Map.copyOf(bootstrapClasses);
        this.classAliases = Map.copyOf(classAliases);
        this.anonymousClasses = Map.copyOf(anonymousClasses);
        this.included = Set.copyOf(included);
        this.settings = settings;
        this.encodedErrorHandler = encodedErrorHandler;
        this.errorHandlerLevels = errorHandlerLevels;
        this.encodedErrorHandlerStack = Collections.unmodifiableList(new ArrayList<>(encodedErrorHandlerStack));
        this.errorHandlerStackLevels = Collections.unmodifiableList(new ArrayList<>(errorHandlerStackLevels));
        this.encodedExceptionHandler = encodedExceptionHandler;
        this.encodedExceptionHandlerStack = Collections.unmodifiableList(new ArrayList<>(encodedExceptionHandlerStack));
        this.encodedAutoloaders = Collections.unmodifiableList(new ArrayList<>(encodedAutoloaders));
        this.symbols = symbols;
        this.mysqliReportMode = mysqliReportMode;
        this.systemLocales = systemLocales;
        this.libxmlUseInternalErrors = libxmlUseInternalErrors;
        this.objectCount = objectPlans.size();
        this.closureCount = closurePlans.size();
        this.refCount = refPlans.size();
        this.arrayCount = arrayPlans.size();
        this.frozenArrayCount = frozenArrayCount;
        this.buildNanos = buildNanos;
    }

    // ------------------------------------------------------------------ restore

    void restore(B1RequestContext ctx) {
        // P1-5: verify/bind symbols
        ctx.useSymbols(symbols);

        // install classes and functions first so allocate() can find ClassDefs and callables
        ctx.anonymousClasses.clear();
        ctx.anonymousClasses.putAll(anonymousClasses);
        bootstrapClasses.forEach((lower, def) -> {
            ctx.classes.put(lower, def);
            ctx.runtimeClasses.add(lower);
        });
        bootstrapFunctions.forEach((name, callable) -> {
            ctx.functions.put(name, callable);
            ctx.runtimeFunctions.add(name);
        });
        ctx.functionsVersion++;

        // P0-2 fix: initialize static property slots for bootstrap classes
        bootstrapClasses.forEach((lower, def) -> {
            if (def.link().ownStaticProps != null) {
                ctx.initializeStatics(ctx.staticProperties, ctx.pendingStatics, lower, def);
            }
        });

        // Restore non-Slot (scalar/string/frozen-array) constants BEFORE allocating objects, because
        // new B1Object(ctx, ..., def) evaluates instance property constant-expression defaults
        // (e.g. WooCommerce ObjectCache::$default_expiration = HOUR_IN_SECONDS).
        constants.forEach((name, encoded) -> {
            if (!(encoded instanceof Slot)) {
                B1Object.retain(encoded);
                ctx.constants.put(name, encoded);
            }
        });

        B1Object[] objects = new B1Object[objectPlans.size()];
        B1Closure[] closures = new B1Closure[closurePlans.size()];
        B1Ref[] refs = new B1Ref[refPlans.size()];
        B1Array[] arrays = new B1Array[arrayPlans.size()];

        for (int i = 0; i < objects.length; i++) objects[i] = objectPlans.get(i).allocate(ctx);
        for (int i = 0; i < closures.length; i++) closures[i] = closurePlans.get(i).allocate(ctx);
        for (int i = 0; i < refs.length; i++) refs[i] = refPlans.get(i).allocate(ctx);
        for (int i = 0; i < arrays.length; i++) arrays[i] = arrayPlans.get(i).allocate(ctx);

        // P0-3: install date state into B1InternalObject before fill
        dateTemplates.forEach((idx, template) -> {
            B1InternalObject obj = (B1InternalObject) objects[idx];
            obj.installInternal(template.copyState(ctx));
        });

        for (int i = 0; i < objects.length; i++) objectPlans.get(i).fill(objects[i], ctx, objects, closures, refs, arrays);
        for (int i = 0; i < closures.length; i++) closurePlans.get(i).fill(closures[i], ctx, objects, closures, refs, arrays);
        for (int i = 0; i < refs.length; i++) refPlans.get(i).fill(refs[i], ctx, objects, closures, refs, arrays);
        for (int i = 0; i < arrays.length; i++) arrayPlans.get(i).fill(arrays[i], ctx, objects, closures, refs, arrays);

        // Restore remaining Slot (object/array/closure/ref) constants BEFORE evaluating pendingStatics
        constants.forEach((name, encoded) -> {
            if (encoded instanceof Slot) {
                Object resolved = resolve(encoded, objects, closures, refs, arrays);
                B1Object.retain(resolved);
                ctx.constants.put(name, resolved);
            }
        });

        // evaluate any pending statics now that bootstrap constants are restored, so slots exist for staticProps
        for (String lower : List.copyOf(ctx.pendingStatics.keySet())) {
            B1RequestContext.ClassDef cls = ctx.classes.get(lower);
            if (cls != null) ctx.updateStatics(cls);
        }

        // P0-1 fix: restore globals with proper ref.bind() for aliased refs
        globals.forEach((name, encoded) -> {
            Object resolved = resolve(encoded, objects, closures, refs, arrays);
            if (resolved instanceof B1Ref ref) {
                ref.bind();
                ctx.globals.put(name, ref);
            } else {
                B1Ref slot = new B1Ref();
                slot.set(ctx, resolved);
                ctx.globals.put(name, slot);
            }
        });

        // P0-2 fix: restore static properties by installing values via setSerializedProperty (bypasses readonly)
        staticProps.forEach((name, encoded) -> {
            Object resolved = resolve(encoded, objects, closures, refs, arrays);
            B1Ref slot = ctx.staticProperties.get(name);
            if (slot != null) {
                if (resolved instanceof B1Ref resolvedRef) {
                    resolvedRef.bind();
                    ctx.staticProperties.put(name, resolvedRef);
                    slot.unbind(ctx);
                } else {
                    slot.setSerializedProperty(ctx, resolved);
                }
            }
        });

        // restore static variables — values must be retained for unboundStatics
        Map<String, Map<String, Object>> resolvedStaticVars = new LinkedHashMap<>();
        staticVariables.forEach((key, slots) -> {
            Map<String, Object> resolved = new LinkedHashMap<>();
            slots.forEach((slotName, encoded) -> {
                if (encoded == UNSET_SENTINEL) return;
                Object value = resolve(encoded, objects, closures, refs, arrays);
                B1Object.retain(value);
                resolved.put(slotName, value);
            });
            resolvedStaticVars.put(key, resolved);
        });
        ctx.unboundStatics = new HashMap<>(resolvedStaticVars);

        ctx.included.addAll(included);

        // restore builtin state, ini
        B1Snapshot.Settings s = settings;
        ctx.builtins.restore(s.builtins());
        ctx.ini = s.ini().isEmpty() ? null : new HashMap<>(s.ini());
        ctx.iniStart = s.ini();

        // P1-6: restore extension settings
        ctx.builtins.core.mysqli.report = mysqliReportMode;
        if (systemLocales != null) ctx.builtins.core.system.restoreLocales(systemLocales);
        ctx.builtins.core.libxml.useInternalErrors(libxmlUseInternalErrors);

        // P1-3 fix: restore exception handler properly (as a callable, not a string)
        B1Thrown.propagate(ctx.dropExceptionHandlers(null));
        if (encodedExceptionHandler != null) {
            Object resolved = resolve(encodedExceptionHandler, objects, closures, refs, arrays);
            B1Object.retain(resolved);
            ctx.exceptionHandler = resolved;
        } else if (s.exceptionHandler() != null) {
            ctx.exceptionHandler = B1Bytes.ofUtf8(s.exceptionHandler());
        }
        // restore exception handler stack
        for (int i = 0; i < encodedExceptionHandlerStack.size(); i++) {
            Object enc = encodedExceptionHandlerStack.get(i);
            if (enc != null) {
                Object resolved = resolve(enc, objects, closures, refs, arrays);
                B1Object.retain(resolved);
                ctx.pushExceptionHandler(resolved);
            } else {
                ctx.pushExceptionHandler(null);
            }
        }

        // P1-3 fix: restore error handler properly
        B1Thrown.propagate(ctx.dropErrorHandlersOnly(null));
        if (encodedErrorHandler != null) {
            Object handler = resolve(encodedErrorHandler, objects, closures, refs, arrays);
            B1Object.retain(handler);
            ctx.errorHandler = handler;
            ctx.errorHandlerLevels = errorHandlerLevels;
            ctx.diagnosticsRunCode = true;
        }
        // restore error handler stack
        for (int i = 0; i < encodedErrorHandlerStack.size(); i++) {
            Object enc = encodedErrorHandlerStack.get(i);
            Object resolved = enc == null ? null : resolve(enc, objects, closures, refs, arrays);
            if (resolved != null) B1Object.retain(resolved);
            ctx.pushErrorHandler(resolved, errorHandlerStackLevels.get(i));
        }

        // P0-6 fix: restore autoloaders
        for (Object enc : encodedAutoloaders) {
            Object resolved = resolve(enc, objects, closures, refs, arrays);
            B1Object.retain(resolved);
            ctx.classRuntime.autoloaders.add(resolved);
        }

        // P1-1 fix: register enum singletons in enumTables
        for (int i = 0; i < objects.length; i++) {
            ObjectPlan plan = objectPlans.get(i);
            if (plan.isEnum) {
                B1Object obj = objects[i];
                ctx.classRuntime.registerRestoredEnum(obj);
            }
        }

        // P0-1 fix: release the temporary +1 allocation count for every graph node
        for (B1Object obj : objects) obj.releaseBootstrapAlloc();
        for (B1Closure closure : closures) closure.releaseBootstrapAlloc();
        for (B1Ref ref : refs) ref.releaseBootstrapAlloc();
        for (B1Array array : arrays) array.releaseBootstrapAlloc();

        ctx.outputStarted = false;
        ctx.outputStartFile = null;
        ctx.outputStartLine = 0;
        ctx.initializeSuperglobals();
    }

    @Override public String toString() {
        return String.format(Locale.ROOT, "B1BootstrapSnapshot[O=%d C=%d R=%d A=%d frozenA=%d classes=%d funcs=%d globals=%d "
                        + "constants=%d included=%d autoloaders=%d buildMs=%.1f]",
                objectCount, closureCount, refCount, arrayCount, frozenArrayCount,
                bootstrapClasses.size(), bootstrapFunctions.size(), globals.size(),
                constants.size(), included.size(), encodedAutoloaders.size(), buildNanos / 1e6);
    }
}
