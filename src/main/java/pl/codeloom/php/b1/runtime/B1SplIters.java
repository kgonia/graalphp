package pl.codeloom.php.b1.runtime;

/**
 * {@code EmptyIterator}, {@code IteratorIterator}, {@code FilterIterator}, {@code CallbackFilterIterator},
 * {@code AppendIterator}, {@code LimitIterator} and {@code RecursiveIteratorIterator}.
 */
final class B1SplIters {
    static final int EM_CURRENT = 150, EM_KEY = 151, EM_NEXT = 152, EM_REWIND = 153, EM_VALID = 154;
    static final int II_CONSTRUCT = 160, II_INNER = 161, II_REWIND = 162, II_VALID = 163, II_CURRENT = 164,
            II_KEY = 165, II_NEXT = 166;
    static final int FI_CONSTRUCT = 170, FI_ACCEPT = 171, FI_REWIND = 172, FI_NEXT = 173;
    static final int CB_CONSTRUCT = 174, CB_ACCEPT = 175;
    static final int AP_CONSTRUCT = 180, AP_APPEND = 181, AP_REWIND = 182, AP_VALID = 183, AP_CURRENT = 184,
            AP_KEY = 185, AP_NEXT = 186, AP_INNER = 187;
    static final int LI_CONSTRUCT = 190, LI_REWIND = 191, LI_VALID = 192, LI_NEXT = 193, LI_CURRENT = 194, LI_KEY = 195,
            LI_INNER = 196;
    static final int RI_CONSTRUCT = 200, RI_REWIND = 201, RI_VALID = 202, RI_CURRENT = 203, RI_KEY = 204, RI_NEXT = 205,
            RI_INNER = 206, RI_DEPTH = 207, RI_SUB = 208, RI_MAX = 209, RI_SET_MAX = 210;

    private B1SplIters() {
    }

    static Object exec(B1RequestContext ctx, Object self, int id, int n, Object a, Object b, Object c) {
        switch (id) {
            case EM_CURRENT: throw ctx.error("BadMethodCallException", "Accessing the value of an EmptyIterator");
            case EM_KEY: throw ctx.error("BadMethodCallException", "Accessing the key of an EmptyIterator");
            case EM_NEXT, EM_REWIND: return null;
            case EM_VALID: return Boolean.FALSE;
            case II_CONSTRUCT: return iiConstruct(ctx, self, a);
            case II_INNER, LI_INNER: return retainInner(iter(ctx, self));
            case II_REWIND: B1Spl.call0(ctx, iter(ctx, self).inner, "rewind"); return null;
            case II_VALID: return Boolean.valueOf(B1Spl.truth(ctx, B1Spl.call0(ctx, iter(ctx, self).inner, "valid")));
            case II_CURRENT: return B1Spl.call0(ctx, iter(ctx, self).inner, "current");
            case II_KEY: return B1Spl.call0(ctx, iter(ctx, self).inner, "key");
            case II_NEXT: B1Spl.call0(ctx, iter(ctx, self).inner, "next"); return null;
            case FI_CONSTRUCT: return fiConstruct(ctx, self, a);
            case FI_ACCEPT: throw ctx.error("BadMethodCallException", "FilterIterator::accept() must be overridden");
            case FI_REWIND: rewindFilter(ctx, self); return null;
            case FI_NEXT: nextFilter(ctx, self); return null;
            case CB_CONSTRUCT: return cbConstruct(ctx, self, a, b);
            case CB_ACCEPT: return Boolean.valueOf(callbackAccept(ctx, self));
            case AP_CONSTRUCT: ((B1InternalObject) self).setInternal(new B1SplAppendState(ctx)); return null;
            case AP_APPEND: appendIter(ctx, self, a); return null;
            case AP_REWIND: rewindAppend(ctx, self); return null;
            case AP_VALID: return Boolean.valueOf(validAppend(ctx, self));
            case AP_CURRENT: return B1Spl.call0(ctx, currentAppend(ctx, self), "current");
            case AP_KEY: return B1Spl.call0(ctx, currentAppend(ctx, self), "key");
            case AP_NEXT: B1Spl.call0(ctx, currentAppend(ctx, self), "next"); return null;
            case AP_INNER: return retainInner(currentOrNull(ctx, self));
            case LI_CONSTRUCT: return limitConstruct(ctx, self, n, a, b, c);
            case LI_REWIND: rewindLimit(ctx, self); return null;
            case LI_VALID: return Boolean.valueOf(validLimit(ctx, self));
            case LI_NEXT: nextLimit(ctx, self); return null;
            case LI_CURRENT: return B1Spl.call0(ctx, limit(ctx, self).inner, "current");
            case LI_KEY: return B1Spl.call0(ctx, limit(ctx, self).inner, "key");
            case RI_CONSTRUCT: return riConstruct(ctx, self, n, a, b);
            case RI_REWIND: rewindRec(ctx, self); return null;
            case RI_VALID: return Boolean.valueOf(rec(ctx, self).positioned);
            case RI_CURRENT: return recCurrent(ctx, self, "current");
            case RI_KEY: return recCurrent(ctx, self, "key");
            case RI_NEXT: nextRec(ctx, self); return null;
            case RI_INNER: return B1Object.retain(rec(ctx, self).root);
            case RI_DEPTH: return Long.valueOf(depth(rec(ctx, self)));
            case RI_SUB: return sub(ctx, self, n, a);
            case RI_MAX: {
                int max = rec(ctx, self).maxDepth;
                return max < 0 ? Boolean.FALSE : Long.valueOf(max);
            }
            case RI_SET_MAX: return setMax(ctx, self, a);
            default: throw new IllegalStateException("spl iter " + id);
        }
    }

    private static B1SplIterState iter(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplIterState st && st.inner != null) return st;
        throw ctx.error("Error", "The " + B1Spl.who(self) + " object has not been initialized");
    }

    private static Object retainInner(B1SplIterState st) {
        return st == null || st.inner == null ? null : B1Object.retain(st.inner);
    }

    private static Object iiConstruct(B1RequestContext ctx, Object self, Object arg) {
        B1SplIterState st = new B1SplIterState(ctx);
        st.inner = B1Spl.unwrap(ctx, B1Spl.who(self), arg);
        ((B1InternalObject) self).setInternal(st);
        return null;
    }

    private static Object fiConstruct(B1RequestContext ctx, Object self, Object arg) {
        B1SplIterState st = new B1SplIterState(ctx);
        st.inner = B1Spl.iteratorArg(ctx, B1Spl.who(self) + "::__construct", "iterator", arg);
        ((B1InternalObject) self).setInternal(st);
        return null;
    }

    private static void rewindFilter(B1RequestContext ctx, Object self) {
        B1Object inner = iter(ctx, self).inner;
        B1Spl.call0(ctx, inner, "rewind");
        skip(ctx, self, inner);
    }

    private static void nextFilter(B1RequestContext ctx, Object self) {
        B1Object inner = iter(ctx, self).inner;
        B1Spl.call0(ctx, inner, "next");
        skip(ctx, self, inner);
    }

    /** Advance while {@code accept()} is false. {@code accept} is dispatched so a subclass override runs. */
    private static void skip(B1RequestContext ctx, Object self, B1Object inner) {
        B1Object obj = (B1Object) self;
        while (B1Spl.truth(ctx, B1Spl.call0(ctx, inner, "valid"))) {
            if (B1Spl.truth(ctx, obj.method(ctx, "accept").invoke0(ctx, obj))) return;
            B1Spl.call0(ctx, inner, "next");
        }
    }

    private static Object cbConstruct(B1RequestContext ctx, Object self, Object it, Object callback) {
        B1SplCallbackState st = new B1SplCallbackState(ctx);
        st.inner = B1Spl.iteratorArg(ctx, "CallbackFilterIterator::__construct", "iterator", it);
        st.callback = B1Object.retain(callback);
        ((B1InternalObject) self).setInternal(st);
        return null;
    }

    private static boolean callbackAccept(B1RequestContext ctx, Object self) {
        B1SplCallbackState st = (B1SplCallbackState) iter(ctx, self);
        Object cur = B1Spl.call0(ctx, st.inner, "current");
        Object key = B1Spl.call0(ctx, st.inner, "key");
        Object result;
        try {
            result = ctx.callInternal(st.callback, new Object[] {cur, key, st.inner});
        } finally {
            B1Object.release(ctx, cur);
            B1Object.release(ctx, key);
        }
        return B1Spl.truth(ctx, result);
    }

    private static B1SplAppendState append(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplAppendState st) return st;
        throw ctx.error("Error", "The AppendIterator object has not been initialized");
    }

    private static void appendIter(B1RequestContext ctx, Object self, Object arg) {
        append(ctx, self).iterators.add(B1Spl.iteratorArg(ctx, "AppendIterator::append", "iterator", arg));
    }

    private static void rewindAppend(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        st.index = 0;
        if (!st.iterators.isEmpty()) B1Spl.call0(ctx, st.iterators.get(0), "rewind");
    }

    private static boolean validAppend(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        while (st.index < st.iterators.size()) {
            if (B1Spl.truth(ctx, B1Spl.call0(ctx, st.iterators.get(st.index), "valid"))) return true;
            st.index++;
            if (st.index < st.iterators.size()) B1Spl.call0(ctx, st.iterators.get(st.index), "rewind");
        }
        return false;
    }

    private static B1Object currentAppend(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        if (st.index < 0 || st.index >= st.iterators.size()) {
            throw ctx.error("RuntimeException", "AppendIterator is not valid");
        }
        return st.iterators.get(st.index);
    }

    private static B1SplIterState currentOrNull(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        if (st.index < 0 || st.index >= st.iterators.size()) return null;
        B1SplIterState view = new B1SplIterState(ctx);
        view.inner = st.iterators.get(st.index);
        return view;
    }

    private static B1SplLimitState limit(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplLimitState st && st.inner != null) return st;
        throw ctx.error("Error", "The LimitIterator object has not been initialized");
    }

    private static Object limitConstruct(B1RequestContext ctx, Object self, int n, Object it, Object offset, Object lim) {
        long off = n >= 2 ? B1Spl.lng(ctx, offset, 0) : 0;
        long count = n >= 3 ? B1Spl.lng(ctx, lim, -1) : -1;
        if (off < 0) throw ctx.error("ValueError", "LimitIterator::__construct(): Argument #2 ($offset) must be greater than or equal to 0");
        if (count < -1) throw ctx.error("ValueError", "LimitIterator::__construct(): Argument #3 ($limit) must be greater than or equal to -1");
        B1SplLimitState st = new B1SplLimitState(ctx);
        st.inner = B1Spl.iteratorArg(ctx, "LimitIterator::__construct", "iterator", it);
        st.offset = (int) off;
        st.limit = (int) count;
        ((B1InternalObject) self).setInternal(st);
        return null;
    }

    private static void rewindLimit(B1RequestContext ctx, Object self) {
        B1SplLimitState st = limit(ctx, self);
        if (ctx.instanceOf(st.inner, "seekableiterator") && st.offset > 0) {
            B1Object.release(ctx, st.inner.method(ctx, "seek").invoke1(ctx, st.inner, Long.valueOf(st.offset)));
        } else {
            B1Spl.call0(ctx, st.inner, "rewind");
            for (int i = 0; i < st.offset; i++) {
                if (!B1Spl.truth(ctx, B1Spl.call0(ctx, st.inner, "valid"))) break;
                B1Spl.call0(ctx, st.inner, "next");
            }
        }
        st.position = st.offset;
    }

    private static boolean validLimit(B1RequestContext ctx, Object self) {
        B1SplLimitState st = limit(ctx, self);
        if (st.limit >= 0 && st.position >= st.offset + st.limit) return false;
        return B1Spl.truth(ctx, B1Spl.call0(ctx, st.inner, "valid"));
    }

    private static void nextLimit(B1RequestContext ctx, Object self) {
        B1SplLimitState st = limit(ctx, self);
        B1Spl.call0(ctx, st.inner, "next");
        st.position++;
    }

    private static B1SplRecState rec(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplRecState st && st.root != null) return st;
        throw ctx.error("Error", "The RecursiveIteratorIterator object has not been initialized");
    }

    private static Object riConstruct(B1RequestContext ctx, Object self, int n, Object it, Object mode) {
        if (!(it instanceof B1Object obj) || !ctx.instanceOf(obj, "recursiveiterator")) {
            throw ctx.error("TypeError", "RecursiveIteratorIterator::__construct(): Argument #1 ($iterator) must be of type RecursiveIterator, "
                    + ctx.typeName(it) + " given");
        }
        int flags = n >= 2 ? (int) B1Spl.lng(ctx, mode, 0) : B1SplRecState.LEAVES_ONLY;
        int base = flags & ~B1SplRecState.CATCH_GET_CHILD;
        if (base < 0 || base > 2) {
            throw ctx.error("OutOfRangeException", "RecursiveIteratorIterator::__construct(): Argument #2 ($mode) must be a RecursiveIteratorIterator::LEAVES_ONLY, RecursiveIteratorIterator::SELF_FIRST or RecursiveIteratorIterator::CHILD_FIRST mode");
        }
        B1SplRecState st = new B1SplRecState(ctx);
        st.root = (B1Object) B1Object.retain(obj);
        st.mode = flags;
        ((B1InternalObject) self).setInternal(st);
        return null;
    }

    private static int depth(B1SplRecState st) {
        return st.stack.isEmpty() ? 0 : st.stack.size() - 1;
    }

    private static boolean canDescend(B1RequestContext ctx, B1SplRecState st, B1Object it) {
        if (st.maxDepth >= 0 && depth(st) >= st.maxDepth) return false;
        return B1Spl.truth(ctx, B1Spl.call0(ctx, it, "haschildren"));
    }

    private static boolean descend(B1RequestContext ctx, B1SplRecState st, B1Object it) {
        Object child;
        try {
            child = B1Spl.call0(ctx, it, "getchildren");
        } catch (RuntimeException ex) {
            if ((st.mode & B1SplRecState.CATCH_GET_CHILD) == 0) throw ex;
            return false;
        }
        if (!(child instanceof B1Object obj) || !ctx.instanceOf(obj, "recursiveiterator")) {
            B1Object.release(ctx, child);
            return false;
        }
        try {
            B1Spl.call0(ctx, obj, "rewind");
        } catch (Throwable ex) {
            B1Thrown.propagate(B1Thrown.released(ctx, obj, ex));
        }
        st.stack.add(new B1SplRecState.Level(obj, B1SplRecState.FRESH));
        return true;
    }

    private static void pop(B1RequestContext ctx, B1SplRecState st) {
        B1SplRecState.Level gone = st.stack.remove(st.stack.size() - 1);
        B1Object.release(ctx, gone.it);
        if (st.stack.isEmpty()) return;
        B1SplRecState.Level parent = st.stack.get(st.stack.size() - 1);
        if (st.baseMode() == B1SplRecState.LEAVES_ONLY) {
            B1Spl.call0(ctx, parent.it, "next");
            parent.phase = B1SplRecState.FRESH;
        } else {
            parent.phase = B1SplRecState.DONE;
        }
    }

    private static void settle(B1RequestContext ctx, B1SplRecState st) {
        int guard = 0;
        while (!st.stack.isEmpty() && guard++ < 100000) {
            B1SplRecState.Level lv = st.stack.get(st.stack.size() - 1);
            if (!B1Spl.truth(ctx, B1Spl.call0(ctx, lv.it, "valid"))) {
                pop(ctx, st);
                continue;
            }
            int base = st.baseMode();
            if (base == B1SplRecState.LEAVES_ONLY) {
                if (lv.phase == B1SplRecState.FRESH) {
                    boolean kids = B1Spl.truth(ctx, B1Spl.call0(ctx, lv.it, "haschildren"));
                    boolean blocked = st.maxDepth >= 0 && depth(st) >= st.maxDepth;
                    if (kids && !blocked) {
                        lv.phase = B1SplRecState.KIDS;
                        if (descend(ctx, st, lv.it)) continue;
                    }
                    // A container that cannot be entered (max depth, or getChildren failed) is not a leaf.
                    if (kids) {
                        B1Spl.call0(ctx, lv.it, "next");
                        lv.phase = B1SplRecState.FRESH;
                        continue;
                    }
                    lv.phase = B1SplRecState.YIELDED;
                }
                st.positioned = true;
                return;
            }
            if (base == B1SplRecState.SELF_FIRST) {
                if (lv.phase == B1SplRecState.FRESH) {
                    lv.phase = B1SplRecState.YIELDED;
                    st.positioned = true;
                    return;
                }
                lv.phase = B1SplRecState.FRESH;
                B1Spl.call0(ctx, lv.it, "next");
                continue;
            }
            if (lv.phase == B1SplRecState.FRESH) {
                if (canDescend(ctx, st, lv.it)) {
                    lv.phase = B1SplRecState.KIDS;
                    if (descend(ctx, st, lv.it)) continue;
                }
                lv.phase = B1SplRecState.YIELDED;
                st.positioned = true;
                return;
            }
            if (lv.phase == B1SplRecState.DONE) {
                lv.phase = B1SplRecState.YIELDED;
                st.positioned = true;
                return;
            }
            lv.phase = B1SplRecState.FRESH;
            B1Spl.call0(ctx, lv.it, "next");
        }
        st.positioned = false;
    }

    private static void rewindRec(B1RequestContext ctx, Object self) {
        B1SplRecState st = rec(ctx, self);
        st.clear();
        B1Spl.call0(ctx, st.root, "rewind");
        st.stack.add(new B1SplRecState.Level((B1Object) B1Object.retain(st.root), B1SplRecState.FRESH));
        settle(ctx, st);
    }

    private static void nextRec(B1RequestContext ctx, Object self) {
        B1SplRecState st = rec(ctx, self);
        if (st.stack.isEmpty()) {
            st.positioned = false;
            return;
        }
        B1SplRecState.Level lv = st.stack.get(st.stack.size() - 1);
        int base = st.baseMode();
        if (base == B1SplRecState.LEAVES_ONLY) {
            B1Spl.call0(ctx, lv.it, "next");
            lv.phase = B1SplRecState.FRESH;
        } else if (base == B1SplRecState.SELF_FIRST && lv.phase == B1SplRecState.YIELDED) {
            if (canDescend(ctx, st, lv.it) && descend(ctx, st, lv.it)) {
                settle(ctx, st);
                return;
            }
            B1Spl.call0(ctx, lv.it, "next");
            lv.phase = B1SplRecState.FRESH;
        } else {
            B1Spl.call0(ctx, lv.it, "next");
            lv.phase = B1SplRecState.FRESH;
        }
        settle(ctx, st);
    }

    private static Object recCurrent(B1RequestContext ctx, Object self, String name) {
        B1SplRecState st = rec(ctx, self);
        if (!st.positioned || st.stack.isEmpty()) return null;
        return B1Spl.call0(ctx, st.stack.get(st.stack.size() - 1).it, name);
    }

    private static Object sub(B1RequestContext ctx, Object self, int n, Object level) {
        B1SplRecState st = rec(ctx, self);
        int at = n >= 1 && level != B1Callable.OMITTED ? (int) B1Spl.lng(ctx, level, 0) : st.stack.size() - 1;
        if (at < 0 || at >= st.stack.size()) return null;
        return B1Object.retain(st.stack.get(at).it);
    }

    private static Object setMax(B1RequestContext ctx, Object self, Object depth) {
        long value = B1Spl.lng(ctx, depth, -1);
        if (value < -1) {
            throw ctx.error("OutOfRangeException", "RecursiveIteratorIterator::setMaxDepth(): Argument #1 ($maxDepth) must be greater than or equal to -1");
        }
        rec(ctx, self).maxDepth = (int) value;
        return null;
    }
}
