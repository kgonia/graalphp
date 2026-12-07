package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.ArrayCore;
import pl.codeloom.php.core.RecursionGuard;

/**
 * The rest of ext/standard/array.c on B1: the set operations with user callbacks (the shared core's
 * {@link ArrayCore}, Truffle PHP's too, decides which entries stay), array_multisort() (ArrayCore's argument rules
 * and row order), and array_walk_recursive(), array_merge_recursive() and array_replace_recursive() over B1's
 * arrays and references as php-src's php_array_walk, php_array_merge_recursive and php_array_replace_recursive
 * treat zvals. Callbacks are checked and pinned at their ZPP positions (B1Module.checked), the arguments held while
 * PHP code runs, and a partial result is given up when a callback throws.
 */
final class B1ArrayExtraBuiltins extends B1Module {
    private static final int UDIFF = 0, UINTERSECT = 1, DIFF_UKEY = 2, INTERSECT_UKEY = 3, DIFF_UASSOC = 4,
            INTERSECT_UASSOC = 5, UDIFF_UASSOC = 6, UINTERSECT_UASSOC = 7, UDIFF_ASSOC = 8, UINTERSECT_ASSOC = 9,
            MULTISORT = 10, WALK_RECURSIVE = 11, MERGE_RECURSIVE = 12, REPLACE_RECURSIVE = 13;
    /** Zend's HT_MAX_SIZE on 64-bit platforms: the most elements an array may have. */
    private static final long HT_MAX_SIZE = 0x40000000L;

    static void register(B1BuiltinRegistry.Builder b) {
        B1ArrayExtraBuiltins m = new B1ArrayExtraBuiltins();
        b.add("array_udiff", m, UDIFF);
        b.add("array_uintersect", m, UINTERSECT);
        b.add("array_diff_ukey", m, DIFF_UKEY);
        b.add("array_intersect_ukey", m, INTERSECT_UKEY);
        b.add("array_diff_uassoc", m, DIFF_UASSOC);
        b.add("array_intersect_uassoc", m, INTERSECT_UASSOC);
        b.add("array_udiff_uassoc", m, UDIFF_UASSOC);
        b.add("array_uintersect_uassoc", m, UINTERSECT_UASSOC);
        b.add("array_udiff_assoc", m, UDIFF_ASSOC);
        b.add("array_uintersect_assoc", m, UINTERSECT_ASSOC);
        b.add("array_multisort", m, MULTISORT);
        b.add("array_walk_recursive", m, WALK_RECURSIVE);
        b.add("array_merge_recursive", m, MERGE_RECURSIVE);
        b.add("array_replace_recursive", m, REPLACE_RECURSIVE);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        return switch (fn.id) {
            // php_array_diff / php_array_intersect: diff, byValue, assoc, a data callback, a key callback
            case UDIFF -> sorted(ctx, fn, args, true, true, false, true, false);
            case UINTERSECT -> sorted(ctx, fn, args, false, true, false, true, false);
            case DIFF_UKEY -> sorted(ctx, fn, args, true, false, false, false, true);
            case INTERSECT_UKEY -> sorted(ctx, fn, args, false, false, false, false, true);
            case DIFF_UASSOC -> sorted(ctx, fn, args, true, false, true, false, true);
            case INTERSECT_UASSOC -> sorted(ctx, fn, args, false, false, true, false, true);
            case UDIFF_UASSOC -> sorted(ctx, fn, args, true, false, true, true, true);
            case UINTERSECT_UASSOC -> sorted(ctx, fn, args, false, false, true, true, true);
            case UDIFF_ASSOC, UINTERSECT_ASSOC -> keyed(ctx, fn, args, fn.id == UDIFF_ASSOC);
            case MULTISORT -> multisort(ctx, args);
            case WALK_RECURSIVE -> walkRecursive(ctx, fn, args);
            case MERGE_RECURSIVE -> mergeRecursive(ctx, fn, args);
            case REPLACE_RECURSIVE -> replaceRecursive(ctx, fn, args);
            default -> throw new IllegalStateException(fn.name);
        };
    }

    /** zend_parse_parameters' "+f"/"+ff": at least one array before the callbacks. */
    private static int arrays(B1RequestContext ctx, B1Builtin fn, Object[] args, int callbacks) {
        if (args.length < 1 + callbacks) throw ctx.error("ArgumentCountError", fn.name + "() expects at least "
                + (1 + callbacks) + " arguments, " + args.length + " given");
        return args.length - callbacks;
    }

    /**
     * A callback of a variadic list (zend_parse_arg_func at a position the arginfo doesn't name): checked and
     * pinned at once, its TypeError without a parameter name.
     */
    private static Checked callbackAt(B1RequestContext ctx, B1Builtin fn, Object callback, int index) {
        // 'self::m' and the like resolve in the caller's scope, with their deprecation
        Object relative = ctx.relativeCallable(callback);
        if (relative instanceof B1RequestContext.ResolvedCallable r) return new Checked(r.target(), B1Object.pin(r.self()), callback);
        Object checked = relative != null ? relative : B1ArrayBuiltins.check(ctx, callback);
        if (!(checked instanceof B1Callable target)) throw ctx.error("TypeError", fn.name + "(): Argument #"
                + (index + 1) + " must be a valid callback, " + checked);
        return pinned(ctx, target, callback);
    }

    /** An element as array functions copy it (zval_add_ref): a reference held by this array alone is its value. */
    private static Object element(B1Array array, int i) {
        return array.rawAt(i) instanceof B1Ref ref && ref.shared() ? ref : array.valueAt(i);
    }

    // ------------------------------------------------------------------ the set operations

    /**
     * php_array_diff and php_array_intersect: the callbacks checked first (ZPP), then ArrayCore.sortedDiff checks
     * and sorts the arrays in turn and walks them; the result is a duplicate of the first array with what it leaves
     * out deleted (holes, for array_rand, as php-src's).
     */
    private static Object sorted(B1RequestContext ctx, B1Builtin fn, Object[] args, boolean diff, boolean byValue,
                                 boolean assoc, boolean userData, boolean userKey) {
        int callbacks = (userData ? 1 : 0) + (userKey ? 1 : 0);
        int count = arrays(ctx, fn, args, callbacks);
        Checked first = callbackAt(ctx, fn, args[count], count);
        Checked second = null;
        Object[] held = null;
        B1Array out = null;
        Throwable pending = null;
        try {
            if (callbacks == 2) second = callbackAt(ctx, fn, args[count + 1], count + 1);
            // the comparisons run PHP code (callbacks, __toString): the arrays stay alive and unchanged meanwhile
            held = hold(args.clone());
            Checked data = userData ? first : null;
            Checked key = userKey ? (userData ? second : first) : null;
            boolean[] removed = ArrayCore.sortedDiff(host(ctx), fn.name, java.util.Arrays.copyOf(args, count), diff,
                    byValue, assoc, data == null ? null : (x, y) -> data.call(ctx, x, y),
                    key == null ? null : (x, y) -> key.call(ctx, x, y));
            // zend_array_dup of the first array (its next free key kept), the entries left out deleted from it
            B1Array source = (B1Array) args[0];
            out = separated(ctx, source, true);
            for (int i = source.size() - 1; i >= 0; i--) if (removed[i]) out.remove(ctx, source.keyAt(i));
        } catch (Throwable ex) { pending = ex; }
        if (held != null) pending = release(ctx, held, pending);
        pending = unpinned(ctx, second, unpinned(ctx, first, pending));
        if (pending != null) throw abandon(ctx, out, pending);
        return out;
    }

    /**
     * php_array_diff_key / php_array_intersect_key with a data callback (array_udiff_assoc, array_uintersect_assoc):
     * the callback checked first, then every array's type, then ArrayCore.keyedDiff; the result is fresh.
     */
    private static Object keyed(B1RequestContext ctx, B1Builtin fn, Object[] args, boolean diff) {
        int count = arrays(ctx, fn, args, 1);
        Checked target = callbackAt(ctx, fn, args[count], count);
        Object[] held = null;
        B1Array out = null;
        Throwable pending = null;
        try {
            for (int i = 0; i < count; i++) {
                if (!(args[i] instanceof B1Array)) throw ArrayCore.notArray(host(ctx), fn.name, i, args[i]);
            }
            held = hold(args.clone());
            boolean[] kept = ArrayCore.keyedDiff(host(ctx), java.util.Arrays.copyOf(args, count), diff,
                    (x, y) -> target.call(ctx, x, y));
            B1Array source = (B1Array) args[0];
            out = new B1Array(0);
            for (int i = 0; i < source.size(); i++) if (kept[i]) out.put(ctx, source.keyAt(i), element(source, i));
        } catch (Throwable ex) { pending = ex; }
        if (held != null) pending = release(ctx, held, pending);
        pending = unpinned(ctx, target, pending);
        if (pending != null) throw abandon(ctx, out, pending);
        return out;
    }

    // ------------------------------------------------------------------ array_multisort

    /**
     * array_multisort(&$array, &...$rest): ArrayCore's argument rules and row order; each array passed by reference
     * is restructured (php-src sorts the separated arrays in place; one passed as a value is sorted for nothing).
     */
    private static Object multisort(B1RequestContext ctx, Object[] args) {
        Object[] values = new Object[args.length];
        for (int i = 0; i < args.length; i++) values[i] = deref(args[i]);
        ArrayCore.Multisort plan = ArrayCore.multisortArguments(host(ctx), values);
        int[] positions = plan.arrays();
        Object[] arrays = new Object[positions.length];
        for (int i = 0; i < arrays.length; i++) arrays[i] = values[positions[i]];
        if (((B1Array) arrays[0]).size() == 0) return Boolean.TRUE;
        // the comparisons can run PHP code (__toString): the arrays stay alive meanwhile
        Object[] held = hold(arrays.clone());
        Throwable pending = null;
        try {
            int[] order = ArrayCore.multisortOrder(host(ctx), plan, arrays);
            // a variable passed twice is one array in php-src (its columns are the same): restructured once
            java.util.Set<B1Ref> done = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (int k = 0; k < positions.length; k++) {
                B1Ref place = ref(args[positions[k]]);
                // a comparison's __toString that replaced the variable's array leaves it: php-src restructures the
                // table it held, now orphaned
                if (place != null && place.get() == arrays[k] && done.add(place)) place.writable(ctx).multisorted(order);
            }
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(release(ctx, held, pending));
        return Boolean.TRUE;
    }

    // ------------------------------------------------------------------ array_walk_recursive

    /**
     * array_walk_recursive(array|object &$array, callable $callback, mixed $arg): array_walk's calls (the element by
     * reference when the callback takes it so, its key, the extra argument), an element holding an array walked in
     * turn through its reference under the array's recursion mark ("Recursion detected" when it has it).
     */
    private static Object walkRecursive(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        B1Ref place = ref(args[0]);
        Object value = deref(args[0]);
        if (value instanceof B1Object) throw ctx.unsupported("array_walk_recursive() of an object");
        if (!(value instanceof B1Array)) throw typeError(ctx, fn, 0, "array", value);
        Object callback = args[1];
        Checked target = checked(ctx, fn, callback, 1, false);
        boolean passArg = has(args, 2);
        Object extra = passArg ? args[2] : null;
        // held across the calls, as php-src's frame holds $arg and the callback
        Object[] held = hold(callback, extra);
        Throwable pending = null;
        try {
            if (place == null) throw ctx.unsupported("array_walk_recursive() of a value");
            walk(ctx, place, place.writable(ctx), target, passArg, extra, new java.util.IdentityHashMap<>());
        } catch (Throwable ex) { pending = ex; }
        pending = release(ctx, held, pending);
        B1Thrown.propagate(unpinned(ctx, target, pending));
        return Boolean.TRUE;
    }

    /**
     * php_array_walk over an array already separated (the place's): held across the calls, the hold counted in
     * walking so that a nested element's SEPARATE_ARRAY sees php-src's refcount, which has no such hold.
     */
    private static void walk(B1RequestContext ctx, B1Ref place, B1Array array, Checked target, boolean passArg,
                             Object extra, java.util.IdentityHashMap<B1Array, Integer> walking) {
        array.retain();
        walking.merge(array, 1, Integer::sum);
        Throwable pending = null;
        try {
            for (int i = 0; i < array.size(); i++) {
                if (place.get() != array) throw ctx.unsupported("array_walk_recursive() of an array the callback replaced");
                Object key = array.keyAt(i);
                if (array.valueAt(i) instanceof B1Array) {
                    nested(ctx, array.reference(ctx, key), target, passArg, extra, walking);
                    continue;
                }
                B1Ref element = target.fn().byRef(0) ? array.reference(ctx, key) : null;
                Object first = element != null ? element : array.valueAt(i);
                Object r = passArg ? target.call(ctx, first, key, extra) : target.call(ctx, first, key);
                B1Object.release(ctx, r);
            }
        } catch (Throwable ex) { pending = ex; }
        if (walking.merge(array, -1, Integer::sum) == 0) walking.remove(array);
        B1Thrown.propagate(B1Thrown.released(ctx, array, pending));
    }

    /**
     * An element holding an array: separated (SEPARATE_ARRAY: an array only the walk's own holds share besides
     * the element stays itself, so a cycle meets its mark), then walked under its recursion mark (left as php-src
     * leaves it).
     */
    private static void nested(B1RequestContext ctx, B1Ref element, Checked target, boolean passArg, Object extra,
                               java.util.IdentityHashMap<B1Array, Integer> walking) {
        B1Object.retain(element);
        Throwable pending = null;
        try {
            B1Array nested = element.get() instanceof B1Array current
                    && current.gcCount() - walking.getOrDefault(current, 0) == 1 ? current : element.writable(ctx);
            RecursionGuard guard = host(ctx).state().recursion;
            if (!guard.enter(nested, RecursionGuard.ARRAY)) throw ctx.error("Error", "Recursion detected");
            boolean walked = false;
            try {
                walk(ctx, element, nested, target, passArg, extra, walking);
                walked = true;
            } finally {
                // the mark stays on an array the callback replaced meanwhile, as php-src's apply count does
                if (walked && element.get() != nested) guard.leaveMarked();
                else guard.leave();
            }
        } catch (Throwable ex) { pending = ex; }
        B1Thrown.propagate(B1Thrown.released(ctx, element, pending));
    }

    // ------------------------------------------------------------------ array_merge_recursive, array_replace_recursive

    private static void checkArrays(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        long count = 0;
        for (int i = 0; i < args.length; i++) {
            if (!(args[i] instanceof B1Array array)) throw ArrayCore.notArray(host(ctx), fn.name, i, args[i]);
            count += array.size();
        }
        if (fn.id == MERGE_RECURSIVE && count >= HT_MAX_SIZE) throw ctx.error("Error",
                "The total number of elements must be lower than " + HT_MAX_SIZE);
    }

    /**
     * SEPARATE_ZVAL of an element holding an array: the array itself when nothing else holds it, else a copy
     * (a reference others share is unwrapped to a copy of its array); owned.
     */
    private static B1Array separated(B1RequestContext ctx, B1Array array, boolean sharedReference) {
        if (sharedReference) array.retain();
        B1Array result = array.writable();
        if (result != array) {
            if (sharedReference) array.release(ctx);
        } else if (!sharedReference) array.retain();
        return result;
    }

    /**
     * array_merge_recursive(array ...$arrays): the first array's elements (integer keys renumbered), then each
     * other merged in (php_array_merge_recursive).
     */
    private static Object mergeRecursive(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        if (args.length == 0) return new B1Array(0);
        checkArrays(ctx, fn, args);
        B1Array first = (B1Array) args[0], dest = new B1Array(first.size());
        try {
            for (int i = 0; i < first.size(); i++) {
                Object key = first.keyAt(i);
                if (key instanceof Long) dest.append(ctx, element(first, i));
                else dest.put(ctx, key, element(first, i));
            }
            for (int i = 1; i < args.length; i++) mergeInto(ctx, dest, (B1Array) args[i]);
        } catch (Throwable ex) { throw abandon(ctx, dest, ex); }
        // php-src returns the other of two arrays as is when one is empty: its layout (array_rand) is the result's
        if (args.length == 2 && (first.size() == 0 || ((B1Array) args[1]).size() == 0))
            dest.inheritHoles(first.mayHaveHoles() || ((B1Array) args[1]).mayHaveHoles());
        return dest;
    }

    /**
     * php_array_merge_recursive: a string key dest has already merges (dest's element made an array, a reference
     * unwrapped, null becoming [null] but a reference to null []; an array merged into it recursively under the
     * recursion mark, anything else appended); other string keys are added, integer keys appended.
     */
    private static void mergeInto(B1RequestContext ctx, B1Array dest, B1Array src) {
        RecursionGuard guard = host(ctx).state().recursion;
        for (int i = 0; i < src.size(); i++) {
            Object key = src.keyAt(i);
            if (key instanceof Long) {
                dest.append(ctx, element(src, i));
                continue;
            }
            Object destEntry = dest.rawOrMissing(key);
            if (destEntry == B1Array.MISSING) {
                dest.put(ctx, key, element(src, i));
                continue;
            }
            Object srcValue = deref(src.rawAt(i)), destValue = deref(destEntry);
            B1Array thash = destValue instanceof B1Array a ? a : null;
            // php-src's other test (src_entry == dest_entry, an odd reference count) compares the two slots:
            // dest is never src here (a new array, its nested arrays separated), so only the mark can refuse
            if (thash != null && guard.isProtected(thash, RecursionGuard.ARRAY))
                throw ctx.error("Error", "Recursion detected");
            if (destValue instanceof B1Object || destValue instanceof B1Closure || srcValue instanceof B1Object
                    || srcValue instanceof B1Closure) throw ctx.unsupported("array_merge_recursive() of objects (convert_to_array)");
            B1Array target;
            if (thash != null) target = separated(ctx, thash, destEntry instanceof B1Ref);
            else {
                target = new B1Array(2);
                if (!(destEntry instanceof B1Ref) || destValue != null) target.append(ctx, destValue);
            }
            try {
                dest.putInit(ctx, key, target);
                if (srcValue instanceof B1Array nested) {
                    boolean marked = thash != null && guard.enter(thash, RecursionGuard.ARRAY);
                    try { mergeInto(ctx, target, nested); }
                    finally { if (marked) guard.leave(); }
                } else target.append(ctx, srcValue);
            } finally { target.release(ctx); }
        }
    }

    /** array_replace_recursive(array $array, array ...$replacements): a copy of the first, each other replaced in. */
    private static Object replaceRecursive(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        checkArrays(ctx, fn, args);
        B1Array first = (B1Array) args[0];
        // php-src replaces into the first argument in place when nothing else holds it (zend_may_modify_arg_in_place:
        // a temporary), else into a copy, which counts each reference once more. Arguments are borrowed, so a
        // first array only one owner holds may be a temporary or a variable's; one passed again is a variable's.
        boolean maybeTemporary = first.unique();
        for (int i = 1; i < args.length && maybeTemporary; i++) maybeTemporary = args[i] != first;
        // zend_array_dup: the keys, the next free key and the pointer kept
        B1Array dest = separated(ctx, first, true);
        try {
            for (int i = 1; i < args.length; i++) replaceInto(ctx, dest, (B1Array) args[i], maybeTemporary);
        } catch (Throwable ex) { throw abandon(ctx, dest, ex); }
        return dest;
    }

    /**
     * php_array_replace_recursive: an array replacing an array (or a reference to one) of the same key is replaced
     * into it recursively, both under the recursion mark; anything else takes the key's slot. php-src's other test
     * (the same reference on both sides with an odd count) counts the copy B1 makes of the first array: when that
     * array may be a temporary php-src replaces in place, so its answer is one B1 can't give and declines.
     */
    private static void replaceInto(B1RequestContext ctx, B1Array dest, B1Array src, boolean maybeTemporary) {
        RecursionGuard guard = host(ctx).state().recursion;
        for (int i = 0; i < src.size(); i++) {
            Object key = src.keyAt(i);
            Object srcEntry = src.rawAt(i);
            Object srcValue = deref(srcEntry);
            Object destEntry = srcValue instanceof B1Array ? dest.rawOrMissing(key) : B1Array.MISSING;
            if (!(deref(destEntry) instanceof B1Array destArray)) {
                dest.putInit(ctx, key, element(src, i));
                continue;
            }
            B1Array srcArray = (B1Array) srcValue;
            if (guard.isProtected(destArray, RecursionGuard.ARRAY) || guard.isProtected(srcArray, RecursionGuard.ARRAY))
                throw ctx.error("Error", "Recursion detected");
            if (srcEntry instanceof B1Ref r && srcEntry == destEntry) {
                if (maybeTemporary)
                    throw ctx.unsupported("array_replace_recursive() of a reference both arrays hold, the first array "
                            + "maybe a temporary (php-src replaces into it in place)");
                if (r.gcCount() % 2 == 1) throw ctx.error("Error", "Recursion detected");
            }
            B1Array target = separated(ctx, destArray, destEntry instanceof B1Ref ref && ref.shared());
            try {
                dest.putInit(ctx, key, target);
                boolean markedTarget = guard.enter(target, RecursionGuard.ARRAY);
                boolean markedSource = guard.enter(srcArray, RecursionGuard.ARRAY);
                try { replaceInto(ctx, target, srcArray, maybeTemporary); }
                finally {
                    if (markedSource) guard.leave();
                    if (markedTarget) guard.leave();
                }
            } finally { target.release(ctx); }
        }
    }
}
