package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.DateTimeCore;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * DatePeriod and its InternalIterator on B1: constructors ((DateTimeInterface, DateInterval, int|DateTimeInterface,
 * int) and the deprecated ISO 8601 string form), createFromISO8601String(), getters, serialization, and foreach
 * iteration producing DateTime or DateTimeImmutable instances matching PHP 8.5.13.
 */
final class B1DatePeriod {
    private B1DatePeriod() {
    }

    static final int P_CONSTRUCT = 200, P_FROM_ISO = 201, P_GET_START = 202, P_GET_END = 203,
            P_GET_INTERVAL = 204, P_GET_RECURRENCES = 205, P_GET_ITERATOR = 206,
            P_SERIALIZE = 207, P_UNSERIALIZE = 208, P_WAKEUP = 209, P_SET_STATE = 210;

    static final int IT_CURRENT = 220, IT_KEY = 221, IT_NEXT = 222, IT_REWIND = 223, IT_VALID = 224,
            IT_CONSTRUCT = 225;

    private static final int EXCLUDE_START_DATE = 1;
    private static final int INCLUDE_END_DATE = 2;

    static B1RequestContext.ClassDef periodClass() {
        String s = "dateperiod", c = "DatePeriod";
        Map<String, B1Callable> m = new LinkedHashMap<>();
        m.put("createfromiso8601string", B1DateMethod.staticMethod(s, c, "createFromISO8601String", P_FROM_ISO,
                false, true, 1, "specification", "options"));
        m.put("__construct", B1DateMethod.instance(s, c, "__construct", P_CONSTRUCT, false, 1,
                "start", "interval", "end", "options"));
        m.put("getstartdate", B1DateMethod.instance(s, c, "getStartDate", P_GET_START, false, 0));
        m.put("getenddate", B1DateMethod.instance(s, c, "getEndDate", P_GET_END, false, 0));
        m.put("getdateinterval", B1DateMethod.instance(s, c, "getDateInterval", P_GET_INTERVAL, false, 0));
        m.put("getrecurrences", B1DateMethod.instance(s, c, "getRecurrences", P_GET_RECURRENCES, false, 0));
        m.put("__serialize", B1DateMethod.instance(s, c, "__serialize", P_SERIALIZE, false, 0));
        m.put("__unserialize", B1DateMethod.instance(s, c, "__unserialize", P_UNSERIALIZE, false, 1, "data"));
        m.put("__wakeup", B1DateMethod.instance(s, c, "__wakeup", P_WAKEUP, false, 0));
        m.put("__set_state", B1DateMethod.staticMethod(s, c, "__set_state", P_SET_STATE, false, false, 1, "array"));
        m.put("getiterator", B1DateMethod.instance(s, c, "getIterator", P_GET_ITERATOR, false, 0));

        Map<String, B1Linkage.ConstDef> consts = new LinkedHashMap<>();
        consts.put("EXCLUDE_START_DATE", new B1Linkage.ConstDef("EXCLUDE_START_DATE", s, c, 1, false,
                (long) EXCLUDE_START_DATE, null));
        consts.put("INCLUDE_END_DATE", new B1Linkage.ConstDef("INCLUDE_END_DATE", s, c, 1, false,
                (long) INCLUDE_END_DATE, null));
        Set<String> ifaces = Set.of("iteratoraggregate", "traversable");
        B1Linkage link = B1Linkage.plain(c, ifaces, m, Collections.unmodifiableMap(consts));
        return new B1RequestContext.ClassDef(c, List.of(), m, Map.of(), Map.of(), null, ifaces, false, null, link);
    }

    static B1RequestContext.ClassDef internalIteratorClass() {
        String s = "internaliterator", c = "InternalIterator";
        Map<String, B1Callable> m = new LinkedHashMap<>();
        m.put("__construct", B1DateMethod.instance(s, c, "__construct", IT_CONSTRUCT, false, 0));
        m.put("current", B1DateMethod.instance(s, c, "current", IT_CURRENT, false, 0));
        m.put("key", B1DateMethod.instance(s, c, "key", IT_KEY, false, 0));
        m.put("next", B1DateMethod.instance(s, c, "next", IT_NEXT, false, 0));
        m.put("rewind", B1DateMethod.instance(s, c, "rewind", IT_REWIND, false, 0));
        m.put("valid", B1DateMethod.instance(s, c, "valid", IT_VALID, false, 0));
        Set<String> ifaces = Set.of("iterator", "traversable");
        B1Linkage link = B1Linkage.plain(c, ifaces, m);
        return new B1RequestContext.ClassDef(c, List.of(), m, Map.of(), Map.of(), null, ifaces, false, null, link);
    }

    static Object execute(B1RequestContext ctx, B1DateMethod m, B1Object self, B1RequestContext.ClassDef called,
                          int count, Object a, Object b, Object c, Object d) {
        return switch (m.kind) {
            case P_CONSTRUCT -> {
                construct(ctx, m, self, count, a, b, c, d);
                yield null;
            }
            case P_FROM_ISO -> createFromIsoBytes(ctx, m, called, B1DateClasses.stringArg(ctx, m, 0, a, "string"), b);
            case P_GET_START -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                yield p.makeStart(ctx);
            }
            case P_GET_END -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                yield p.makeEnd(ctx);
            }
            case P_GET_INTERVAL -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                yield p.makeInterval(ctx);
            }
            case P_GET_RECURRENCES -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                long rec = p.recurrences - (p.includeStartDate ? 1L : 0L) - (p.includeEndDate ? 1L : 0L);
                yield rec <= 0 ? null : rec;
            }
            case P_GET_ITERATOR -> {
                periodState(ctx, self);
                B1DateState.PeriodIterObj iterState = new B1DateState.PeriodIterObj(ctx, (B1InternalObject) self);
                yield ctx.allocateInternal("InternalIterator", iterState);
            }
            case P_SERIALIZE -> serializePeriod(ctx, self);
            case P_UNSERIALIZE -> {
                unserializePeriod(ctx, m, self, a);
                yield null;
            }
            case P_WAKEUP -> {
                B1DateClasses.deprecateWakeup(ctx, "DatePeriod");
                wakeupPeriod(ctx, self);
                yield null;
            }
            case P_SET_STATE -> setStatePeriod(ctx, m, called, a);
            case IT_CONSTRUCT -> throw ctx.error("Error", "Cannot manually construct InternalIterator");
            case IT_REWIND -> {
                iterRewind(ctx, iterState(ctx, self));
                yield null;
            }
            case IT_VALID -> iterState(ctx, self).valid;
            case IT_KEY -> iterState(ctx, self).index;
            case IT_CURRENT -> iterCurrent(ctx, iterState(ctx, self));
            case IT_NEXT -> {
                iterNext(ctx, iterState(ctx, self));
                yield null;
            }
            default -> throw new IllegalStateException("unknown DatePeriod method " + m.kind);
        };
    }

    static Object dispatchPeriodIter(B1RequestContext ctx, B1DateState.PeriodIterObj it, int op) {
        return switch (op) {
            case 0 -> { iterRewind(ctx, it); yield null; }
            case 1 -> Boolean.valueOf(it.valid);
            case 2 -> iterCurrent(ctx, it);
            case 3 -> Long.valueOf(it.index);
            case 4 -> { iterNext(ctx, it); yield null; }
            default -> throw new IllegalStateException("unknown InternalIterator op " + op);
        };
    }

    private static B1DateState.PeriodObj periodState(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.PeriodObj p)) {
            throw ctx.error("DateObjectError", "Object of type " + ctx.typeName(self) + " is not a DatePeriod");
        }
        p.checkInitialized(ctx, self);
        return p;
    }

    private static B1DateState.PeriodIterObj iterState(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.PeriodIterObj it)) {
            throw ctx.error("Error", "Invalid InternalIterator state");
        }
        return it;
    }

    static B1DateState.PeriodObj requirePeriodObj(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.PeriodObj p)) {
            throw ctx.error("DateObjectError", "Invalid DatePeriod object");
        }
        return p;
    }

    static void checkIsoConstructArgs(B1RequestContext ctx, int count, Object a, Object b) {
        if (a instanceof B1Object && ctx.instanceOf(a, "datetimeinterface")) {
            throw constructSignatureError(ctx);
        }
        if (count == 2 && b != B1Callable.OMITTED && b instanceof B1Object o
                && o.method(ctx, "__tostring") == null) {
            throw constructSignatureError(ctx);
        }
        if (a instanceof B1Array || a instanceof B1Closure
                || a instanceof B1Object o && o.method(ctx, "__tostring") == null) {
            throw constructSignatureError(ctx);
        }
    }

    static void constructFromIsoBytes(B1RequestContext ctx, B1DateMethod m, B1DateState.PeriodObj p,
                                      byte[] spec, Object optionsArg) {
        long options = optionsArg == B1Callable.OMITTED ? 0L
                : CoreArgs.integer(ctx.builtins().host, optionsArg, m.display, 2, "options");
        ctx.diagnostic("Deprecated",
                "Calling DatePeriod::__construct(string $isostr, int $options = 0) is deprecated, use DatePeriod::createFromISO8601String() instead");
        initFromIso(ctx, p, spec, options, m.display, false);
    }

    private static void construct(B1RequestContext ctx, B1DateMethod m, B1Object self, int count,
                                  Object a, Object b, Object c, Object d) {
        B1DateState.PeriodObj p = requirePeriodObj(ctx, self);
        if (count <= 2) {
            checkIsoConstructArgs(ctx, count, a, b);
            byte[] spec = B1DateClasses.stringArg(ctx, m, 0, a, "string");
            constructFromIsoBytes(ctx, m, p, spec, b);
            return;
        }
        if (!(a instanceof B1Object startObj && B1DateState.of(startObj) instanceof B1DateState.DateObj startState)
                || !(b instanceof B1Object intObj && B1DateState.of(b) instanceof B1DateState.IntervalObj intState)) {
            throw constructSignatureError(ctx);
        }
        startState.checkInitialized(ctx, startObj);
        intState.checkInitialized(ctx, intObj);

        B1DateState.DateObj endDateState = null;
        B1Object endArgObj = null;
        long recurrences = 0;
        if (c instanceof B1Object eo && B1DateState.of(eo) instanceof B1DateState.DateObj es) {
            es.checkInitialized(ctx, eo);
            endDateState = es;
            endArgObj = eo;
        } else if (c instanceof Long n) {
            recurrences = n;
        } else if (!ctx.strict() && (c instanceof Double || c instanceof Boolean
                || c instanceof B1Bytes || c instanceof String)) {
            recurrences = CoreArgs.integer(ctx.builtins().host, c, m.display, 3, "end");
        } else {
            throw constructSignatureError(ctx);
        }

        long options = d == B1Callable.OMITTED ? 0L
                : CoreArgs.integer(ctx.builtins().host, d, m.display, 4, "options");

        if (endDateState == null && (recurrences < 1 || recurrences > 2147483639L)) {
            throw ctx.error("DateMalformedPeriodStringException",
                    "DatePeriod::__construct(): Recurrence count must be greater or equal to 1 and lower than 2147483640");
        }

        p.startClass = startObj.definition();
        p.startImmutable = startState.immutable;
        p.start = startState.value;
        p.current = null;
        p.end = endDateState == null ? null : endDateState.value;
        p.copyIntervalFrom(intState);
        p.includeStartDate = (options & EXCLUDE_START_DATE) == 0;
        p.includeEndDate = (options & INCLUDE_END_DATE) != 0;
        p.recurrences = (endArgObj == null ? recurrences : 0L)
                + (p.includeStartDate ? 1L : 0L) + (p.includeEndDate ? 1L : 0L);
        p.initialized = true;
    }

    private static B1Thrown constructSignatureError(B1RequestContext ctx) {
        return ctx.error("TypeError",
                "DatePeriod::__construct() accepts (DateTimeInterface, DateInterval, int [, int]), or (DateTimeInterface, DateInterval, DateTime [, int]), or (string [, int]) as arguments");
    }

    static Object createFromIsoBytes(B1RequestContext ctx, B1DateMethod m, B1RequestContext.ClassDef called,
                                     byte[] spec, Object optionsArg) {
        long options = optionsArg == B1Callable.OMITTED ? 0L
                : CoreArgs.integer(ctx.builtins().host, optionsArg, m.display, 2, "options");
        B1DateState.PeriodObj p = new B1DateState.PeriodObj(ctx);
        initFromIso(ctx, p, spec, options, "DatePeriod::createFromISO8601String", true);
        return B1DateClasses.instantiateWithState(ctx, called, p);
    }

    private static void initFromIso(B1RequestContext ctx, B1DateState.PeriodObj p, byte[] spec, long options,
                                    String caller, boolean immutableStart) {
        Object parsed = DateTimeCore.parseIsoPeriod(ctx.builtins().host, spec, caller);
        if (parsed instanceof String err) {
            throw ctx.error("DateMalformedPeriodStringException", err);
        }
        DateTimeCore.IsoPeriod iso = (DateTimeCore.IsoPeriod) parsed;
        p.startClass = ctx.classDefinition(immutableStart ? "datetimeimmutable" : "datetime");
        p.startImmutable = immutableStart;
        p.start = iso.start();
        p.current = null;
        p.end = iso.end();
        long[] dur = iso.duration();
        p.intervalRel.clear();
        p.intervalRel.y = dur[0];
        p.intervalRel.m = dur[1];
        p.intervalRel.d = dur[2];
        p.intervalRel.h = dur[3];
        p.intervalRel.i = dur[4];
        p.intervalRel.s = dur[5];
        p.intervalHasDays = false;
        p.intervalFromString = false;
        p.intervalDateString = null;
        p.includeStartDate = (options & EXCLUDE_START_DATE) == 0;
        p.includeEndDate = (options & INCLUDE_END_DATE) != 0;
        p.recurrences = iso.recurrences() + (p.includeStartDate ? 1L : 0L) + (p.includeEndDate ? 1L : 0L);
        p.initialized = true;
    }

    // ------------------------------------------------------------------ iterator protocol

    private static void iterRewind(B1RequestContext ctx, B1DateState.PeriodIterObj it) {
        B1DateState.PeriodObj p = periodState(ctx, it.periodObject);
        DateTimeCore.Value val = p.start;
        if (!p.includeStartDate) {
            val = DateTimeCore.stepPeriod(ctx.builtins().host, val, p.intervalRel);
        }
        it.index = 0;
        applyPeriodStep(ctx, it, p, val);
    }

    private static void iterNext(B1RequestContext ctx, B1DateState.PeriodIterObj it) {
        B1DateState.PeriodObj p = periodState(ctx, it.periodObject);
        DateTimeCore.Value base = p.current != null ? p.current : p.start;
        DateTimeCore.Value nextVal = DateTimeCore.stepPeriod(ctx.builtins().host, base, p.intervalRel);
        it.index++;
        applyPeriodStep(ctx, it, p, nextVal);
    }

    private static void applyPeriodStep(B1RequestContext ctx, B1DateState.PeriodIterObj it,
                                        B1DateState.PeriodObj p, DateTimeCore.Value val) {
        boolean imm = p.startImmutable;
        B1RequestContext.ClassDef yieldCls = ctx.classDefinition(imm ? "datetimeimmutable" : "datetime");
        B1Object made = B1DateClasses.instantiateDate(ctx, yieldCls, imm, val);
        try {
            p.current = val;
            it.setCurrentYielded(made);
        } finally {
            B1Object.release(ctx, made);
        }
        if (p.end == null) {
            it.valid = it.index < p.recurrences;
            return;
        }
        DateTimeCore.Value endVal = p.end;
        if (val.sse() == endVal.sse()) {
            it.valid = p.includeEndDate ? val.us() <= endVal.us() : val.us() < endVal.us();
        } else {
            it.valid = val.sse() < endVal.sse();
        }
    }

    private static Object iterCurrent(B1RequestContext ctx, B1DateState.PeriodIterObj it) {
        periodState(ctx, it.periodObject);
        return it.currentYielded == null ? null : B1Object.retain(it.currentYielded);
    }

    // ------------------------------------------------------------------ serialization & __set_state

    private static B1Array serializePeriod(B1RequestContext ctx, B1Object self) {
        B1DateState.PeriodObj p = periodState(ctx, self);
        B1Array out = new B1Array(8);
        B1Object s = p.makeStart(ctx);
        B1Object c = null;
        B1Object e = null;
        B1Object iv = null;
        try {
            c = p.makeCurrent(ctx);
            e = p.makeEnd(ctx);
            iv = p.makeInterval(ctx);
            out.put(ctx, B1Bytes.ofUtf8("start"), s);
            out.put(ctx, B1Bytes.ofUtf8("current"), c);
            out.put(ctx, B1Bytes.ofUtf8("end"), e);
            out.put(ctx, B1Bytes.ofUtf8("interval"), iv);
            out.put(ctx, B1Bytes.ofUtf8("recurrences"), p.recurrences);
            out.put(ctx, B1Bytes.ofUtf8("include_start_date"), p.includeStartDate);
            out.put(ctx, B1Bytes.ofUtf8("include_end_date"), p.includeEndDate);
            B1DateClasses.appendUserPropertiesToSerialize(ctx, self, out);
            return out;
        } catch (Throwable ex) {
            throw B1Module.abandon(ctx, out, ex);
        } finally {
            Throwable pending = null;
            pending = B1Thrown.released(ctx, s, pending);
            pending = B1Thrown.released(ctx, c, pending);
            pending = B1Thrown.released(ctx, e, pending);
            pending = B1Thrown.released(ctx, iv, pending);
            B1Thrown.propagate(pending);
        }
    }

    private static void unserializePeriod(B1RequestContext ctx, B1DateMethod m, B1Object self, Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "data", "array", arg);
        }
        applyPeriodArray(ctx, self, data, true);
    }

    private static void wakeupPeriod(B1RequestContext ctx, B1Object self) {
        B1Array props = self.rawDynamicAndDeclaredArray(ctx);
        try {
            applyPeriodArray(ctx, self, props, false);
        } finally {
            B1Object.release(ctx, props);
        }
    }

    private static Object setStatePeriod(B1RequestContext ctx, B1DateMethod m, B1RequestContext.ClassDef called,
                                         Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "array", "array", arg);
        }
        B1DateState.PeriodObj p = new B1DateState.PeriodObj(ctx);
        B1Object obj = B1DateClasses.instantiateWithState(ctx, ctx.classDefinition("dateperiod"), p);
        try {
            applyPeriodArray(ctx, obj, data, false);
            return obj;
        } catch (Throwable ex) {
            throw B1Module.abandon(ctx, obj, ex);
        }
    }

    private static void applyPeriodArray(B1RequestContext ctx, B1Object self, B1Array data, boolean restoreExtra) {
        if (!(B1DateState.of(self) instanceof B1DateState.PeriodObj p) || data == null) {
            throw invalidPeriodSerialization(ctx);
        }
        Object s = B1DateClasses.derefOrMissing(data, "start");
        Object c = B1DateClasses.derefOrMissing(data, "current");
        Object e = B1DateClasses.derefOrMissing(data, "end");
        Object iv = B1DateClasses.derefOrMissing(data, "interval");
        Object rec = B1DateClasses.derefOrMissing(data, "recurrences");
        Object incS = B1DateClasses.derefOrMissing(data, "include_start_date");
        Object incE = B1DateClasses.derefOrMissing(data, "include_end_date");

        if (!(s instanceof B1Object startObj && B1DateState.of(startObj) instanceof B1DateState.DateObj sd && sd.initialized)
                || !(iv instanceof B1Object ivObj && B1DateState.of(ivObj) instanceof B1DateState.IntervalObj id && id.initialized)
                || !(rec instanceof Long recVal) || !(incS instanceof Boolean incStart) || !(incE instanceof Boolean incEnd)) {
            throw invalidPeriodSerialization(ctx);
        }
        B1DateState.DateObj cd = null;
        if (c != null) {
            if (!(c instanceof B1Object co && B1DateState.of(co) instanceof B1DateState.DateObj cdo && cdo.initialized)) {
                throw invalidPeriodSerialization(ctx);
            }
            cd = cdo;
        }
        B1DateState.DateObj ed = null;
        if (e != null) {
            if (!(e instanceof B1Object eo && B1DateState.of(eo) instanceof B1DateState.DateObj edo && edo.initialized)) {
                throw invalidPeriodSerialization(ctx);
            }
            ed = edo;
        }
        p.startClass = startObj.definition();
        p.startImmutable = sd.immutable;
        p.start = sd.value;
        p.current = cd == null ? null : cd.value;
        p.end = ed == null ? null : ed.value;
        p.copyIntervalFrom(id);
        p.recurrences = recVal;
        p.includeStartDate = incStart;
        p.includeEndDate = incEnd;
        p.initialized = true;
        if (restoreExtra) {
            B1DateClasses.restoreExtraProperties(ctx, self, data,
                    Set.of("start", "current", "end", "interval", "recurrences", "include_start_date", "include_end_date"),
                    false);
        }
    }

    private static B1Thrown invalidPeriodSerialization(B1RequestContext ctx) {
        return ctx.error("Error", "Invalid serialization data for DatePeriod object");
    }
}
