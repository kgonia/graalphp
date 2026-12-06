package pl.codeloom.php.b1.runtime;

/**
 * {@code EmptyIterator}, {@code IteratorIterator}, {@code FilterIterator}, {@code CallbackFilterIterator},
 * {@code RegexIterator}, {@code RecursiveRegexIterator}, {@code AppendIterator}, {@code LimitIterator} and
 * {@code RecursiveIteratorIterator}.
 */
final class B1SplIters {
    static final int EM_CURRENT = 150, EM_KEY = 151, EM_NEXT = 152, EM_REWIND = 153, EM_VALID = 154;
    static final int II_CONSTRUCT = 160, II_INNER = 161, II_REWIND = 162, II_VALID = 163, II_CURRENT = 164,
            II_KEY = 165, II_NEXT = 166;
    static final int FI_CONSTRUCT = 170, FI_ACCEPT = 171, FI_REWIND = 172, FI_NEXT = 173;
    static final int CB_CONSTRUCT = 174, CB_ACCEPT = 175;
    static final int AP_CONSTRUCT = 180, AP_APPEND = 181, AP_REWIND = 182, AP_VALID = 183, AP_CURRENT = 184,
            AP_KEY = 185, AP_NEXT = 186, AP_INNER = 187, AP_INDEX = 188, AP_ARRAY_ITER = 189;
    static final int LI_CONSTRUCT = 190, LI_REWIND = 191, LI_VALID = 192, LI_NEXT = 193, LI_CURRENT = 194, LI_KEY = 195,
            LI_INNER = 196, LI_POS = 197, LI_SEEK = 198;
    static final int RI_CONSTRUCT = 200, RI_REWIND = 201, RI_VALID = 202, RI_CURRENT = 203, RI_KEY = 204, RI_NEXT = 205,
            RI_INNER = 206, RI_DEPTH = 207, RI_SUB = 208, RI_MAX = 209, RI_SET_MAX = 210,
            RI_BEGIN_ITER = 211, RI_END_ITER = 212, RI_BEGIN_CHILDREN = 213, RI_END_CHILDREN = 214,
            RI_NEXT_ELEMENT = 215, RI_CALL_HAS = 216, RI_CALL_GET = 217;
    static final int RX_CONSTRUCT = 220, RX_ACCEPT = 221, RX_GET_MODE = 222, RX_SET_MODE = 223, RX_GET_FLAGS = 224,
            RX_SET_FLAGS = 225, RX_GET_PREG = 226, RX_SET_PREG = 227, RX_GET_REGEX = 228,
            RR_CONSTRUCT = 230, RR_ACCEPT = 231, RR_HAS = 232, RR_CHILDREN = 233;
    private static final String MODES = "must be RegexIterator::MATCH, RegexIterator::GET_MATCH, "
            + "RegexIterator::ALL_MATCHES, RegexIterator::SPLIT, or RegexIterator::REPLACE";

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
            case II_REWIND: B1Object.release(ctx, B1Spl.call0(ctx, iter(ctx, self).inner, "rewind")); return null;
            case II_VALID: return Boolean.valueOf(B1Spl.truth(ctx, B1Spl.call0(ctx, iter(ctx, self).inner, "valid")));
            case II_CURRENT: {
                B1SplIterState st = iter(ctx, self);
                if (st instanceof B1SplRegexState rx && rx.hasCurrent) return B1Object.retain(rx.current);
                return B1Spl.call0(ctx, st.inner, "current");
            }
            case II_KEY: {
                B1SplIterState st = iter(ctx, self);
                if (st instanceof B1SplRegexState rx && rx.hasKey) return B1Object.retain(rx.key);
                return B1Spl.call0(ctx, st.inner, "key");
            }
            case II_NEXT: B1Object.release(ctx, B1Spl.call0(ctx, iter(ctx, self).inner, "next")); return null;
            case FI_CONSTRUCT: return fiConstruct(ctx, self, a);
            case FI_ACCEPT: throw ctx.error("BadMethodCallException", "FilterIterator::accept() must be overridden");
            case FI_REWIND: rewindFilter(ctx, self); return null;
            case FI_NEXT: nextFilter(ctx, self); return null;
            case CB_CONSTRUCT: return cbConstruct(ctx, self, a, b);
            case CB_ACCEPT: return Boolean.valueOf(callbackAccept(ctx, self));
            case RX_ACCEPT: return Boolean.valueOf(regexAccept(ctx, self));
            case RX_GET_MODE: return regex(ctx, self).mode;
            case RX_SET_MODE: {
                long mode = B1Spl.lng(ctx, a, 0);
                if (mode < 0 || mode > B1SplRegexState.REPLACE)
                    throw ctx.error("ValueError", "RegexIterator::setMode(): Argument #1 ($mode) " + MODES);
                regex(ctx, self).mode = mode;
                return null;
            }
            case RX_GET_FLAGS: return regex(ctx, self).flags;
            case RX_SET_FLAGS: regex(ctx, self).flags = B1Spl.lng(ctx, a, 0); return null;
            case RX_GET_PREG: {
                B1SplRegexState st = regex(ctx, self);
                return st.useFlags ? st.pregFlags : 0L;
            }
            case RX_SET_PREG: {
                B1SplRegexState st = regex(ctx, self);
                st.pregFlags = B1Spl.lng(ctx, a, 0);
                st.useFlags = true;
                return null;
            }
            case RX_GET_REGEX: return regex(ctx, self).regex;
            case RR_ACCEPT: return Boolean.valueOf(recursiveRegexAccept(ctx, self));
            case RR_HAS:
                return Boolean.valueOf(B1Spl.truth(ctx, B1Spl.call0(ctx, regex(ctx, self).inner, "haschildren")));
            case RR_CHILDREN: return regexChildren(ctx, self);
            case AP_CONSTRUCT: B1Spl.setState(self, new B1SplAppendState(ctx)); return null;
            case AP_APPEND: appendIter(ctx, self, a); return null;
            case AP_REWIND: rewindAppend(ctx, self); return null;
            case AP_VALID: return Boolean.valueOf(validAppend(ctx, self));
            case AP_CURRENT: return appendCurrentOrKey(ctx, self, true);
            case AP_KEY: return appendCurrentOrKey(ctx, self, false);
            case AP_NEXT: nextAppend(ctx, self); return null;
            case AP_INNER: return appendInner(ctx, self);
            case AP_INDEX: return appendIndex(ctx, self);
            case AP_ARRAY_ITER: return appendArrayIter(ctx, self);
            case LI_CONSTRUCT: return limitConstruct(ctx, self, n, a, b, c);
            case LI_REWIND: rewindLimit(ctx, self); return null;
            case LI_VALID: return Boolean.valueOf(validLimit(ctx, self));
            case LI_NEXT: nextLimit(ctx, self); return null;
            case LI_CURRENT: return B1Spl.call0(ctx, limit(ctx, self).inner, "current");
            case LI_KEY: return B1Spl.call0(ctx, limit(ctx, self).inner, "key");
            case LI_POS: return Long.valueOf(limit(ctx, self).position);
            case LI_SEEK: return seekLimit(ctx, self, a);
            case RI_CONSTRUCT: return riConstruct(ctx, self, n, a, b, c);
            case RI_REWIND: rewindRec(ctx, self); return null;
            case RI_VALID: return Boolean.valueOf(rec(ctx, self).positioned);
            case RI_CURRENT: return recCurrent(ctx, self, "current");
            case RI_KEY: return recCurrent(ctx, self, "key");
            case RI_NEXT: nextRec(ctx, self); return null;
            case RI_INNER: return B1Object.retain(rec(ctx, self).currentSub());
            case RI_DEPTH: return Long.valueOf(depth(rec(ctx, self)));
            case RI_SUB: return sub(ctx, self, n, a);
            case RI_MAX: {
                int max = rec(ctx, self).maxDepth;
                return max < 0 ? Boolean.FALSE : Long.valueOf(max);
            }
            case RI_SET_MAX: return setMax(ctx, self, a);
            case RI_BEGIN_ITER, RI_END_ITER, RI_BEGIN_CHILDREN, RI_END_CHILDREN, RI_NEXT_ELEMENT:
                rec(ctx, self);
                return null;
            case RI_CALL_HAS:
                return Boolean.valueOf(B1Spl.truth(ctx, B1Spl.call0(ctx, rec(ctx, self).currentSub(), "haschildren")));
            case RI_CALL_GET:
                return B1Spl.call0(ctx, rec(ctx, self).currentSub(), "getchildren");
            default: throw new IllegalStateException("spl iter " + id);
        }
    }

    private static B1SplIterState iter(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplIterState st && st.inner != null) return st;
        throw ctx.error("Error", "The object is in an invalid state as the parent constructor was not called");
    }

    private static Object retainInner(B1SplIterState st) {
        return st == null || st.inner == null ? null : B1Object.retain(st.inner);
    }

    private static Object iiConstruct(B1RequestContext ctx, Object self, Object arg) {
        B1SplIterState st = new B1SplIterState(ctx);
        st.inner = B1Spl.unwrap(ctx, "IteratorIterator::__construct", arg);
        B1Spl.setState(self, st);
        return null;
    }

    private static Object fiConstruct(B1RequestContext ctx, Object self, Object arg) {
        B1SplIterState st = new B1SplIterState(ctx);
        st.inner = B1Spl.iteratorArg(ctx, "FilterIterator::__construct", "iterator", arg);
        B1Spl.setState(self, st);
        return null;
    }

    private static void rewindFilter(B1RequestContext ctx, Object self) {
        B1SplIterState st = iter(ctx, self);
        B1Object inner = st.inner;
        if (st instanceof B1SplRegexState rx) rx.clearMade();
        B1Object.release(ctx, B1Spl.call0(ctx, inner, "rewind"));
        skip(ctx, self, inner);
    }

    private static void nextFilter(B1RequestContext ctx, Object self) {
        B1SplIterState st = iter(ctx, self);
        B1Object inner = st.inner;
        if (st instanceof B1SplRegexState rx) rx.clearMade();
        B1Object.release(ctx, B1Spl.call0(ctx, inner, "next"));
        skip(ctx, self, inner);
    }

    /** Advance while {@code accept()} is false. {@code accept} is dispatched so a subclass override runs. */
    private static void skip(B1RequestContext ctx, Object self, B1Object inner) {
        B1Object obj = (B1Object) self;
        while (B1Spl.truth(ctx, B1Spl.call0(ctx, inner, "valid"))) {
            if (B1Spl.truth(ctx, B1Spl.call0(ctx, obj, "accept"))) return;
            if (obj instanceof B1InternalObject in && in.internal() instanceof B1SplRegexState rx) rx.clearMade();
            B1Object.release(ctx, B1Spl.call0(ctx, inner, "next"));
        }
    }

    private static B1SplRegexState regex(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplRegexState st && st.inner != null) return st;
        throw ctx.error("Error", "The object is in an invalid state as the parent constructor was not called");
    }

    /**
     * spl_dual_it_construct of DIT_RegexIterator ("OS|lll"): the iterator, then the mode's range, then the pattern
     * compiled (a warning there is the InvalidArgumentException EH_THROW makes of it). Five arguments set use_flags.
     */
    static Object regexConstruct(B1RequestContext ctx, Object self, boolean recursive, int count, Object it, Object pattern,
                                 Object mode, Object flags, Object pregFlags) {
        String cls = recursive ? "RecursiveRegexIterator" : "RegexIterator";
        String display = cls + "::__construct";
        if (recursive && !(it instanceof B1Object obj && ctx.instanceOf(obj, "recursiveiterator")))
            throw ctx.error("TypeError", display + "(): Argument #1 ($iterator) must be of type RecursiveIterator, "
                    + ctx.typeName(it) + " given");
        B1SplRegexState st = new B1SplRegexState(ctx);
        st.inner = B1Spl.iteratorArg(ctx, display, "iterator", it);
        try {
            st.regex = B1Bytes.wrap(ctx.stringBytes(pattern));
            st.mode = count > 2 ? B1Spl.lng(ctx, mode, 0) : 0;
            st.flags = count > 3 ? B1Spl.lng(ctx, flags, 0) : 0;
            st.pregFlags = count > 4 ? B1Spl.lng(ctx, pregFlags, 0) : 0;
            st.useFlags = count >= 5;
            if (st.mode < 0 || st.mode > B1SplRegexState.REPLACE)
                throw ctx.error("ValueError", display + "(): Argument #3 ($mode) " + MODES);
            String[] warning = new String[1];
            if (ctx.builtins().pcre().filterMatch(st.regex, new byte[0], warning) < 0)
                throw ctx.error("InvalidArgumentException", display + "(): " + warning[0]);
        } catch (Throwable ex) {
            Throwable pending = ex;
            try { st.close(); } catch (Throwable closing) { pending = B1Thrown.chain(ctx, closing, pending); }
            B1Thrown.propagate(pending);
        }
        B1Spl.setState(self, st);
        return null;
    }

    /**
     * RegexIterator::accept: the subject is the current element (an array is never accepted) or with USE_KEY the
     * key, as a string; MATCH tests it, GET_MATCH and ALL_MATCHES make the element preg_match(_all)'s groups, SPLIT
     * preg_split's pieces, REPLACE (of the element, or with USE_KEY the key) preg_replace's result with the
     * replacement property; INVERT_MATCH negates the answer.
     */
    private static boolean regexAccept(B1RequestContext ctx, Object self) {
        B1SplRegexState st = regex(ctx, self);
        if (!B1Spl.truth(ctx, B1Spl.call0(ctx, st.inner, "valid"))) return false;
        boolean useKey = (st.flags & B1SplRegexState.USE_KEY) != 0;
        Object value = B1Spl.call0(ctx, st.inner, useKey ? "key" : "current");
        byte[] subject;
        try {
            Object plain = value instanceof B1Ref ref ? ref.get() : value;
            if (!useKey && plain instanceof B1Array) return false;
            subject = ctx.stringBytes(plain);
        } finally {
            B1Object.release(ctx, value);
        }
        pl.codeloom.php.core.PcreCore pcre = ctx.builtins().pcre();
        boolean accepted;
        switch ((int) st.mode) {
            case B1SplRegexState.GET_MATCH, B1SplRegexState.ALL_MATCHES -> {
                B1Ref groups = new B1Ref();
                Object count;
                try {
                    count = pcre.match(st.regex, subject, groups, st.useFlags ? st.pregFlags : 0, 0,
                            st.mode == B1SplRegexState.ALL_MATCHES);
                    made(ctx, st, false, taken(ctx, groups));
                } finally {
                    groups.set(ctx, null);
                }
                accepted = count instanceof Long n && n > 0;
            }
            case B1SplRegexState.SPLIT -> {
                Object pieces = pcre.split(st.regex, subject, -1, st.pregFlags);
                accepted = pieces instanceof B1Array array && array.size() > 1;
                made(ctx, st, false, pieces);
            }
            case B1SplRegexState.REPLACE -> {
                Object replacement = ((B1Object) self).read("replacement");
                B1Bytes with = B1Bytes.wrap(ctx.stringBytes(replacement));
                B1Ref count = new B1Ref();
                Object replaced;
                try {
                    Object result = pcre.replace("preg_replace", st.regex, with, B1Bytes.wrap(subject), -1, count, false);
                    replaced = taken(ctx, count);
                    made(ctx, st, useKey, result);
                } finally {
                    count.set(ctx, null);
                }
                accepted = replaced instanceof Long n && n > 0;
            }
            default -> accepted = pcre.filterMatch(st.regex, subject, new String[1]) > 0;
        }
        return (st.flags & B1SplRegexState.INVERT_MATCH) != 0 ? !accepted : accepted;
    }

    /** The value a by-reference result was assigned (owned), the reference emptied. */
    private static Object taken(B1RequestContext ctx, B1Ref ref) {
        Object value = B1Object.retain(ref.get());
        ref.set(ctx, null);
        return value;
    }

    /** accept()'s element (owned) in place of the inner iterator's current element, or with key its key. */
    private static void made(B1RequestContext ctx, B1SplRegexState st, boolean key, Object owned) {
        Object old = key ? (st.hasKey ? st.key : null) : (st.hasCurrent ? st.current : null);
        if (key) { st.key = owned; st.hasKey = true; }
        else { st.current = owned; st.hasCurrent = true; }
        B1Object.release(ctx, old);
    }

    /** RecursiveRegexIterator::accept: an array element is accepted when not empty, any other as RegexIterator's. */
    private static boolean recursiveRegexAccept(B1RequestContext ctx, Object self) {
        B1SplRegexState st = regex(ctx, self);
        if (!B1Spl.truth(ctx, B1Spl.call0(ctx, st.inner, "valid"))) return false;
        Object value = st.hasCurrent ? B1Object.retain(st.current) : B1Spl.call0(ctx, st.inner, "current");
        try {
            Object plain = value instanceof B1Ref ref ? ref.get() : value;
            if (plain instanceof B1Array array) return array.size() > 0;
        } finally {
            B1Object.release(ctx, value);
        }
        return regexAccept(ctx, self);
    }

    /** RecursiveRegexIterator::getChildren: new static(the inner children, regex, mode, flags, preg flags). */
    private static Object regexChildren(B1RequestContext ctx, Object self) {
        B1SplRegexState st = regex(ctx, self);
        Object children = B1Spl.call0(ctx, st.inner, "getchildren");
        try {
            B1Object obj = (B1Object) self;
            B1Object child = ctx.allocate(obj.type, obj.definition().name());
            try {
                B1Object.release(ctx, obj.method(ctx, "__construct").invoke(ctx, child,
                        new Object[] {children, st.regex, st.mode, st.flags, st.pregFlags}));
            } catch (Throwable ex) {
                B1Thrown.propagate(B1Thrown.released(ctx, child, ex));
            }
            return child;
        } finally {
            B1Object.release(ctx, children);
        }
    }

    private static Object cbConstruct(B1RequestContext ctx, Object self, Object it, Object callback) {
        B1SplCallbackState st = new B1SplCallbackState(ctx);
        st.inner = B1Spl.iteratorArg(ctx, "CallbackFilterIterator::__construct", "iterator", it);
        st.callback = B1Object.retain(callback);
        B1Spl.setState(self, st);
        return null;
    }

    private static boolean callbackAccept(B1RequestContext ctx, Object self) {
        B1SplCallbackState st = (B1SplCallbackState) iter(ctx, self);
        Object cur = B1Spl.call0(ctx, st.inner, "current");
        Object key = null;
        Object result = null;
        try {
            key = B1Spl.call0(ctx, st.inner, "key");
            result = ctx.callInternal(st.callback, new Object[] {cur, key, st.inner});
        } finally {
            B1Object.release(ctx, cur);
            B1Object.release(ctx, key);
        }
        return B1Spl.truth(ctx, result);
    }

    private static B1SplAppendState append(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplAppendState st) return st;
        throw ctx.error("Error", "The object is in an invalid state as the parent constructor was not called");
    }

    private static void appendIter(B1RequestContext ctx, Object self, Object arg) {
        B1SplAppendState st = append(ctx, self);
        B1Object it = B1Spl.iteratorArg(ctx, "AppendIterator::append", "iterator", arg);
        st.iterators.add(it);
        if (st.arrayIter != null && st.arrayIter.internal() instanceof B1SplArrayState arrSt) {
            arrSt.writableStorage(ctx).append(ctx, it);
        }
        if (!st.valid && st.index == st.iterators.size() - 1) {
            B1Object.release(ctx, B1Spl.call0(ctx, it, "rewind"));
            st.valid = validAppend(ctx, self);
        }
    }

    private static void rewindAppend(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        st.index = 0;
        if (st.iterators.isEmpty()) {
            st.valid = false;
            return;
        }
        B1Object.release(ctx, B1Spl.call0(ctx, st.iterators.get(0), "rewind"));
        st.valid = validAppend(ctx, self);
    }

    private static boolean validAppend(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        while (st.index < st.iterators.size()) {
            if (B1Spl.truth(ctx, B1Spl.call0(ctx, st.iterators.get(st.index), "valid"))) {
                st.valid = true;
                return true;
            }
            st.index++;
            if (st.index < st.iterators.size()) {
                B1Object.release(ctx, B1Spl.call0(ctx, st.iterators.get(st.index), "rewind"));
            }
        }
        st.valid = false;
        return false;
    }

    private static void nextAppend(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        if (st.index >= 0 && st.index < st.iterators.size()) {
            B1Object.release(ctx, B1Spl.call0(ctx, st.iterators.get(st.index), "next"));
            validAppend(ctx, self);
        }
    }

    private static Object appendCurrentOrKey(B1RequestContext ctx, Object self, boolean current) {
        B1SplAppendState st = append(ctx, self);
        if (!st.valid || st.index < 0 || st.index >= st.iterators.size()) {
            return null;
        }
        return B1Spl.call0(ctx, st.iterators.get(st.index), current ? "current" : "key");
    }

    private static Object appendInner(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        if (!st.valid || st.index < 0 || st.index >= st.iterators.size()) return null;
        return B1Object.retain(st.iterators.get(st.index));
    }

    private static Object appendIndex(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        if (!st.valid || st.index < 0 || st.index >= st.iterators.size()) return null;
        return Long.valueOf(st.index);
    }

    private static Object appendArrayIter(B1RequestContext ctx, Object self) {
        B1SplAppendState st = append(ctx, self);
        if (st.arrayIter == null) {
            B1InternalObject ai = (B1InternalObject) ctx.allocate("arrayiterator", "ArrayIterator");
            ai.constructing = false;
            B1SplArrayState arr = new B1SplArrayState(ctx);
            arr.storage = new B1Array(st.iterators.size());
            for (int i = 0; i < st.iterators.size(); i++) {
                arr.storage.append(ctx, st.iterators.get(i));
            }
            B1Spl.setState(ai, arr);
            st.arrayIter = ai;
        }
        return B1Object.retain(st.arrayIter);
    }

    private static B1SplLimitState limit(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplLimitState st && st.inner != null) return st;
        throw ctx.error("Error", "The object is in an invalid state as the parent constructor was not called");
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
        B1Spl.setState(self, st);
        return null;
    }

    private static void rewindLimit(B1RequestContext ctx, Object self) {
        B1SplLimitState st = limit(ctx, self);
        B1Object.release(ctx, B1Spl.call0(ctx, st.inner, "rewind"));
        st.position = 0;
        if (st.offset > 0) {
            if (ctx.instanceOf(st.inner, "seekableiterator")) {
                try {
                    B1Object.release(ctx, B1Spl.call1(ctx, st.inner, "seek", Long.valueOf(st.offset)));
                    st.position = st.offset;
                } catch (B1Thrown ex) {
                    if (ctx.instanceOf(ex.exception, "outofboundsexception")) {
                        B1Object.release(ctx, ex.exception);
                        st.position = st.offset;
                    } else {
                        throw ex;
                    }
                }
            } else {
                while (st.position < st.offset && B1Spl.truth(ctx, B1Spl.call0(ctx, st.inner, "valid"))) {
                    B1Object.release(ctx, B1Spl.call0(ctx, st.inner, "next"));
                    st.position++;
                }
            }
        }
    }

    private static boolean validLimit(B1RequestContext ctx, Object self) {
        B1SplLimitState st = limit(ctx, self);
        if (st.position < st.offset) return false;
        if (st.limit >= 0 && st.position >= (long) st.offset + st.limit) return false;
        return B1Spl.truth(ctx, B1Spl.call0(ctx, st.inner, "valid"));
    }

    private static void nextLimit(B1RequestContext ctx, Object self) {
        B1SplLimitState st = limit(ctx, self);
        B1Object.release(ctx, B1Spl.call0(ctx, st.inner, "next"));
        st.position++;
    }

    private static Object seekLimit(B1RequestContext ctx, Object self, Object posArg) {
        B1SplLimitState st = limit(ctx, self);
        long pos = B1Spl.lng(ctx, posArg, 0);
        if (pos < st.offset) {
            throw ctx.error("OutOfBoundsException", "Cannot seek to " + pos + " which is below the offset " + st.offset);
        }
        if (st.limit >= 0 && pos >= (long) st.offset + st.limit) {
            throw ctx.error("OutOfBoundsException", "Cannot seek to " + pos + " which is behind offset "
                    + st.offset + " plus count " + st.limit);
        }
        if (ctx.instanceOf(st.inner, "seekableiterator")) {
            B1Object.release(ctx, B1Spl.call1(ctx, st.inner, "seek", Long.valueOf(pos)));
            st.position = (int) pos;
        } else {
            if (pos < st.position) {
                B1Object.release(ctx, B1Spl.call0(ctx, st.inner, "rewind"));
                st.position = 0;
            }
            while (st.position < pos && B1Spl.truth(ctx, B1Spl.call0(ctx, st.inner, "valid"))) {
                B1Object.release(ctx, B1Spl.call0(ctx, st.inner, "next"));
                st.position++;
            }
        }
        return Long.valueOf(st.position);
    }

    private static B1SplRecState rec(B1RequestContext ctx, Object self) {
        if (self instanceof B1InternalObject in && in.internal() instanceof B1SplRecState st && st.root != null) return st;
        throw ctx.error("Error", "The " + B1Spl.who(self) + " instance wasn't initialized properly");
    }

    private static Object riConstruct(B1RequestContext ctx, Object self, int n, Object it, Object modeArg, Object flagsArg) {
        B1Object root;
        if (it instanceof B1Object obj && ctx.instanceOf(obj, "iteratoraggregate") && !ctx.instanceOf(obj, "recursiveiterator")) {
            Object unwrapped = B1Spl.unwrap(ctx, "RecursiveIteratorIterator::__construct", obj);
            if (!(unwrapped instanceof B1Object rObj) || !ctx.instanceOf(rObj, "recursiveiterator")) {
                String given = ctx.typeName(unwrapped);
                B1Object.release(ctx, unwrapped);
                throw ctx.error("TypeError", "RecursiveIteratorIterator::__construct(): Argument #1 ($iterator) must be of type Traversable, "
                        + given + " given");
            }
            root = rObj;
        } else if (it instanceof B1Object obj && ctx.instanceOf(obj, "recursiveiterator")) {
            root = (B1Object) B1Object.retain(obj);
        } else {
            throw ctx.error("TypeError", "RecursiveIteratorIterator::__construct(): Argument #1 ($iterator) must be of type RecursiveIterator, "
                    + ctx.typeName(it) + " given");
        }
        int mode = n >= 2 ? (int) B1Spl.lng(ctx, modeArg, B1SplRecState.LEAVES_ONLY) : B1SplRecState.LEAVES_ONLY;
        int flags = n >= 3 ? (int) B1Spl.lng(ctx, flagsArg, 0) : 0;
        B1SplRecState st = new B1SplRecState(ctx);
        st.root = root;
        st.mode = mode;
        st.flags = flags;
        B1Spl.setState(self, st);
        return null;
    }

    private static int depth(B1SplRecState st) {
        return st.stack.isEmpty() ? 0 : st.stack.size() - 1;
    }

    /** Exact php-src {@code spl_recursive_it_move_forward_ex} state machine with hook invocations. */
    private static void stepRec(B1RequestContext ctx, B1Object self, B1SplRecState st) {
        int guard = 0;
        while (!st.stack.isEmpty() && guard++ < 100000) {
            int levelIdx = st.stack.size() - 1;
            B1SplRecState.Level lv = st.stack.get(levelIdx);
            switch (lv.state) {
                case B1SplRecState.RS_NEXT:
                    B1Object.release(ctx, B1Spl.call0(ctx, lv.it, "next"));
                    lv.state = B1SplRecState.RS_TEST;
                    // fall through
                case B1SplRecState.RS_TEST: {
                    if (!B1Spl.truth(ctx, B1Spl.call0(ctx, lv.it, "valid"))) {
                        if (levelIdx > 0) {
                            B1Object.release(ctx, B1Spl.call0(ctx, self, "endchildren"));
                            B1SplRecState.Level gone = st.stack.remove(levelIdx);
                            B1Object.release(ctx, gone.it);
                            continue;
                        }
                        if (st.inIteration) {
                            st.inIteration = false;
                            B1Object.release(ctx, B1Spl.call0(ctx, self, "enditeration"));
                        }
                        B1SplRecState.Level rootLv = st.stack.remove(0);
                        B1Object.release(ctx, rootLv.it);
                        st.positioned = false;
                        return;
                    }
                    boolean hasChildren = B1Spl.truth(ctx, B1Spl.call0(ctx, self, "callhaschildren"));
                    if (hasChildren) {
                        boolean allowed = st.maxDepth < 0 || st.maxDepth > levelIdx;
                        switch (st.mode) {
                            case B1SplRecState.LEAVES_ONLY:
                                lv.state = allowed ? B1SplRecState.RS_CHILD : B1SplRecState.RS_NEXT;
                                continue;
                            case B1SplRecState.SELF_FIRST:
                                lv.state = allowed ? B1SplRecState.RS_CHILD : B1SplRecState.RS_NEXT;
                                B1Object.release(ctx, B1Spl.call0(ctx, self, "nextelement"));
                                st.positioned = true;
                                return;
                            case B1SplRecState.CHILD_FIRST:
                                if (allowed) {
                                    lv.state = B1SplRecState.RS_CHILD;
                                    continue;
                                }
                                lv.state = B1SplRecState.RS_NEXT;
                                B1Object.release(ctx, B1Spl.call0(ctx, self, "nextelement"));
                                st.positioned = true;
                                return;
                            default:
                                lv.state = B1SplRecState.RS_NEXT;
                                B1Object.release(ctx, B1Spl.call0(ctx, self, "nextelement"));
                                st.positioned = true;
                                return;
                        }
                    }
                    lv.state = B1SplRecState.RS_NEXT;
                    B1Object.release(ctx, B1Spl.call0(ctx, self, "nextelement"));
                    st.positioned = true;
                    return;
                }
                case B1SplRecState.RS_SELF:
                    lv.state = B1SplRecState.RS_NEXT;
                    B1Object.release(ctx, B1Spl.call0(ctx, self, "nextelement"));
                    st.positioned = true;
                    return;
                case B1SplRecState.RS_CHILD: {
                    Object child;
                    try {
                        child = B1Spl.call0(ctx, self, "callgetchildren");
                    } catch (B1Thrown phpEx) {
                        if ((st.flags & B1SplRecState.CATCH_GET_CHILD) == 0) throw phpEx;
                        B1Object.release(ctx, phpEx.exception);
                        lv.state = B1SplRecState.RS_NEXT;
                        continue;
                    }
                    if (!(child instanceof B1Object childObj) || !ctx.instanceOf(childObj, "recursiveiterator")) {
                        B1Object.release(ctx, child);
                        throw ctx.error("UnexpectedValueException",
                                "Objects returned by RecursiveIterator::getChildren() must implement RecursiveIterator");
                    }
                    lv.state = st.mode == B1SplRecState.CHILD_FIRST ? B1SplRecState.RS_SELF : B1SplRecState.RS_NEXT;
                    st.stack.add(new B1SplRecState.Level(childObj, B1SplRecState.RS_START));
                    continue;
                }
                case B1SplRecState.RS_START:
                    B1Object.release(ctx, B1Spl.call0(ctx, lv.it, "rewind"));
                    lv.state = B1SplRecState.RS_TEST;
                    B1Object.release(ctx, B1Spl.call0(ctx, self, "beginchildren"));
                    continue;
                default:
                    throw new IllegalStateException("spl rec state " + lv.state);
            }
        }
        st.positioned = false;
    }

    private static void rewindRec(B1RequestContext ctx, Object self) {
        B1Object selfObj = (B1Object) self;
        B1SplRecState st = rec(ctx, self);
        st.clear();
        st.stack.add(new B1SplRecState.Level((B1Object) B1Object.retain(st.root), B1SplRecState.RS_TEST));
        B1Object.release(ctx, B1Spl.call0(ctx, st.root, "rewind"));
        if (!st.inIteration) {
            st.inIteration = true;
            B1Object.release(ctx, B1Spl.call0(ctx, selfObj, "beginiteration"));
        }
        stepRec(ctx, selfObj, st);
    }

    private static void nextRec(B1RequestContext ctx, Object self) {
        B1Object selfObj = (B1Object) self;
        B1SplRecState st = rec(ctx, self);
        if (st.stack.isEmpty()) {
            st.positioned = false;
            return;
        }
        stepRec(ctx, selfObj, st);
    }

    private static Object recCurrent(B1RequestContext ctx, Object self, String name) {
        B1SplRecState st = rec(ctx, self);
        if (!st.positioned || st.stack.isEmpty()) return null;
        return B1Spl.call0(ctx, st.stack.get(st.stack.size() - 1).it, name);
    }

    private static Object sub(B1RequestContext ctx, Object self, int n, Object level) {
        B1SplRecState st = rec(ctx, self);
        int cur = depth(st);
        int at = n >= 1 && level != B1Callable.OMITTED && level != null ? (int) B1Spl.lng(ctx, level, cur) : cur;
        if (at == 0 && st.stack.isEmpty()) {
            return B1Object.retain(st.root);
        }
        if (at < 0 || at >= st.stack.size()) return null;
        return B1Object.retain(st.stack.get(at).it);
    }

    private static Object setMax(B1RequestContext ctx, Object self, Object depthArg) {
        long value = B1Spl.lng(ctx, depthArg, -1);
        if (value < -1) {
            throw ctx.error("ValueError", "RecursiveIteratorIterator::setMaxDepth(): Argument #1 ($maxDepth) must be greater than or equal to -1");
        }
        rec(ctx, self).maxDepth = (int) value;
        return null;
    }

    /**
     * Method forwarding on {@code RecursiveIteratorIterator} and {@code IteratorIterator} (php-src's
     * {@code spl_recursive_it_get_method} / {@code spl_dual_it_get_method}). Returns null if not handled.
     */
    static B1Callable forwardedMethod(B1RequestContext ctx, B1InternalObject recv, String lowerName, String name) {
        B1Object inner = null;
        if (recv.definition().isA("recursiveiteratoriterator")) {
            B1SplRecState st = rec(ctx, recv);
            inner = st.currentSub();
        } else if (recv.definition().isA("iteratoriterator")) {
            if (recv.definition().isA("appenditerator")) {
                B1SplAppendState ap = append(ctx, recv);
                inner = ap.valid && ap.index >= 0 && ap.index < ap.iterators.size() ? ap.iterators.get(ap.index) : null;
            } else {
                inner = iter(ctx, recv).inner;
            }
        }
        if (inner == null) return null;
        B1Callable target = inner.method(ctx, lowerName);
        if (target != null && ctx.callableFromScopeOf(target)) {
            return new SplForward(target, inner);
        }
        B1Callable magic = inner.method(ctx, "__call");
        if (magic != null) {
            return new SplForward(new B1MagicCall(magic, name, false), inner);
        }
        return null;
    }

    /** Forwards a resolved method call to an inner sub-iterator without array allocation on fixed arities. */
    private static final class SplForward extends B1Callable {
        private final B1Callable target;
        private final B1Object inner;

        SplForward(B1Callable target, B1Object inner) {
            super(copyByRef(target), target.locals);
            this.target = target;
            this.inner = inner;
            this.display = target.display;
            this.requiredParams = target.requiredParams;
            this.variadic = target.variadic;
            this.refTail = target.refTail;
            this.hasByRef = target.hasByRef;
            this.consumes = target.consumes;
            this.takesOwned = target.takesOwned;
        }

        private static boolean[] copyByRef(B1Callable target) {
            boolean[] refs = new boolean[target.arity()];
            for (int i = 0; i < refs.length; i++) refs[i] = target.byRef(i);
            return refs;
        }

        @Override
        boolean isMagicCall() {
            return target.isMagicCall();
        }

        private void handOff(B1RequestContext ctx) {
            if (ctx.moved == this) ctx.moved = target;
            B1Frame caller = ctx.frame();
            if (caller != null) caller.transferDiscarded(this, target);
        }

        @Override
        public Object invoke0(B1RequestContext ctx, B1Object self) {
            handOff(ctx);
            B1Object.retain(inner);
            Throwable pending = null;
            Object res = null;
            try {
                res = target.invoke0(ctx, inner);
            } catch (Throwable ex) {
                pending = ex;
            }
            try {
                B1Object.release(ctx, inner);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
            if (pending != null) B1Thrown.propagate(B1Thrown.released(ctx, res, pending));
            return res;
        }

        @Override
        public Object invoke1(B1RequestContext ctx, B1Object self, Object a) {
            handOff(ctx);
            B1Object.retain(inner);
            Throwable pending = null;
            Object res = null;
            try {
                res = target.invoke1(ctx, inner, a);
            } catch (Throwable ex) {
                pending = ex;
            }
            try {
                B1Object.release(ctx, inner);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
            if (pending != null) B1Thrown.propagate(B1Thrown.released(ctx, res, pending));
            return res;
        }

        @Override
        public Object invoke2(B1RequestContext ctx, B1Object self, Object a, Object b) {
            handOff(ctx);
            B1Object.retain(inner);
            Throwable pending = null;
            Object res = null;
            try {
                res = target.invoke2(ctx, inner, a, b);
            } catch (Throwable ex) {
                pending = ex;
            }
            try {
                B1Object.release(ctx, inner);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
            if (pending != null) B1Thrown.propagate(B1Thrown.released(ctx, res, pending));
            return res;
        }

        @Override
        public Object invoke3(B1RequestContext ctx, B1Object self, Object a, Object b, Object c) {
            handOff(ctx);
            B1Object.retain(inner);
            Throwable pending = null;
            Object res = null;
            try {
                res = target.invoke3(ctx, inner, a, b, c);
            } catch (Throwable ex) {
                pending = ex;
            }
            try {
                B1Object.release(ctx, inner);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
            if (pending != null) B1Thrown.propagate(B1Thrown.released(ctx, res, pending));
            return res;
        }

        @Override
        public Object invoke(B1RequestContext ctx, B1Object self, Object[] args) {
            handOff(ctx);
            B1Object.retain(inner);
            Throwable pending = null;
            Object res = null;
            try {
                res = target.invoke(ctx, inner, args);
            } catch (Throwable ex) {
                pending = ex;
            }
            try {
                B1Object.release(ctx, inner);
            } catch (Throwable ex) {
                pending = B1Thrown.chain(ctx, ex, pending);
            }
            if (pending != null) B1Thrown.propagate(B1Thrown.released(ctx, res, pending));
            return res;
        }
    }
}
