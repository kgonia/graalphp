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
                          int count, B1DateClasses.Held held) {
        return switch (m.kind) {
            case P_CONSTRUCT -> {
                construct(ctx, m, self, count, held);
                yield null;
            }
            case P_FROM_ISO -> createFromIso(ctx, m, called, held);
            case P_GET_START -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                yield B1DateClasses.cloneDateInternal(ctx, p.start);
            }
            case P_GET_END -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                yield p.end == null ? null : B1DateClasses.cloneDateInternal(ctx, p.end);
            }
            case P_GET_INTERVAL -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                yield B1DateClasses.cloneDateInternal(ctx, p.interval);
            }
            case P_GET_RECURRENCES -> {
                B1DateState.PeriodObj p = periodState(ctx, self);
                if (p.end != null) yield null;
                yield p.recurrences - (p.includeStartDate ? 1L : 0L) - (p.includeEndDate ? 1L : 0L);
            }
            case P_GET_ITERATOR -> {
                periodState(ctx, self);
                B1DateState.PeriodIterObj iterState = new B1DateState.PeriodIterObj(ctx, (B1InternalObject) self);
                yield ctx.allocateInternal("InternalIterator", iterState);
            }
            case P_SERIALIZE -> serializePeriod(ctx, self);
            case P_UNSERIALIZE -> {
                unserializePeriod(ctx, m, self, held.at(0));
                yield null;
            }
            case P_WAKEUP -> {
                B1DateClasses.deprecateWakeup(ctx, "DatePeriod");
                wakeupPeriod(ctx, self);
                yield null;
            }
            case P_SET_STATE -> setStatePeriod(ctx, m, called, held.at(0));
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

    private static void construct(B1RequestContext ctx, B1DateMethod m, B1Object self, int count,
                                  B1DateClasses.Held held) {
        if (!(B1DateState.of(self) instanceof B1DateState.PeriodObj p)) {
            throw ctx.error("DateObjectError", "Invalid DatePeriod object");
        }
        Object arg0 = held.at(0);
        if (count <= 2 && !(arg0 instanceof B1Object && ctx.instanceOf(arg0, "datetimeinterface"))) {
            if (count == 2 && held.at(1) != B1Callable.OMITTED && held.at(1) instanceof B1Object
                    && !(held.at(1) instanceof B1Object o && o.method(ctx, "__tostring") != null)) {
                throw constructSignatureError(ctx);
            }
            byte[] spec = safeIsoBytes(ctx, m, held, 0);
            long options = held.at(1) == B1Callable.OMITTED ? 0L
                    : CoreArgs.integer(ctx.builtins().host, held.at(1), m.display, 2, "options");
            ctx.diagnostic("Deprecated",
                    "Calling DatePeriod::__construct(string $isostr, int $options = 0) is deprecated, use DatePeriod::createFromISO8601String() instead");
            initFromIso(ctx, p, spec, options, m.display, false);
            return;
        }
        if (count < 3) {
            throw constructSignatureError(ctx);
        }
        Object arg1 = held.at(1);
        Object arg2 = held.at(2);
        if (!(arg0 instanceof B1Object startObj && B1DateState.of(startObj) instanceof B1DateState.DateObj startState)
                || !(arg1 instanceof B1Object intObj && B1DateState.of(arg1) instanceof B1DateState.IntervalObj intState)) {
            throw constructSignatureError(ctx);
        }
        startState.checkInitialized(ctx, startObj);
        intState.checkInitialized(ctx, intObj);

        B1DateState.DateObj endDateState = null;
        B1Object endArgObj = null;
        long recurrences = 0;
        if (arg2 instanceof B1Object eo && B1DateState.of(eo) instanceof B1DateState.DateObj es) {
            es.checkInitialized(ctx, eo);
            endDateState = es;
            endArgObj = eo;
        } else if (arg2 instanceof Long n) {
            recurrences = n;
        } else if (!ctx.strict() && (arg2 instanceof Double || arg2 instanceof Boolean
                || arg2 instanceof B1Bytes || arg2 instanceof String)) {
            recurrences = CoreArgs.integer(ctx.builtins().host, arg2, m.display, 3, "end");
        } else {
            throw constructSignatureError(ctx);
        }

        long options = held.at(3) == B1Callable.OMITTED ? 0L
                : CoreArgs.integer(ctx.builtins().host, held.at(3), m.display, 4, "options");

        if (endDateState == null && (recurrences < 1 || recurrences > 2147483639L)) {
            throw ctx.error("DateMalformedPeriodStringException",
                    "DatePeriod::__construct(): Recurrence count must be greater or equal to 1 and lower than 2147483640");
        }

        B1RequestContext.ClassDef startCls = startObj.definition();
        boolean startImm = startState.immutable;
        B1Object madeStart = B1DateClasses.instantiateDate(ctx, startCls, startImm, startState.value);
        B1Object madeEnd = endDateState == null ? null
                : B1DateClasses.instantiateDate(ctx, startCls, startImm, endDateState.value);
        B1Object madeInterval = (B1Object) B1DateClasses.cloneDateInternal(ctx, intObj);
        try {
            p.setStart(madeStart);
            p.setCurrent(null);
            p.setEnd(madeEnd);
            p.setInterval(madeInterval);
            p.includeStartDate = (options & EXCLUDE_START_DATE) == 0;
            p.includeEndDate = (options & INCLUDE_END_DATE) != 0;
            p.recurrences = (endArgObj == null ? recurrences : 0L)
                    + (p.includeStartDate ? 1L : 0L) + (p.includeEndDate ? 1L : 0L);
            p.initialized = true;
        } finally {
            B1Object.release(ctx, madeStart);
            B1Object.release(ctx, madeEnd);
            B1Object.release(ctx, madeInterval);
        }
    }

    private static byte[] safeIsoBytes(B1RequestContext ctx, B1DateMethod m, B1DateClasses.Held held, int index) {
        Object val = held.at(index);
        if (val instanceof B1Array || val instanceof B1Closure
                || val instanceof B1Object o && o.method(ctx, "__tostring") == null) {
            throw constructSignatureError(ctx);
        }
        return held.string(ctx, m, index, "string");
    }

    private static B1Thrown constructSignatureError(B1RequestContext ctx) {
        return ctx.error("TypeError",
                "DatePeriod::__construct() accepts (DateTimeInterface, DateInterval, int [, int]), or (DateTimeInterface, DateInterval, DateTime [, int]), or (string [, int]) as arguments");
    }

    private static Object createFromIso(B1RequestContext ctx, B1DateMethod m, B1RequestContext.ClassDef called,
                                        B1DateClasses.Held held) {
        byte[] spec = held.string(ctx, m, 0, "string");
        long options = held.at(1) == B1Callable.OMITTED ? 0L
                : CoreArgs.integer(ctx.builtins().host, held.at(1), m.display, 2, "options");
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
        B1RequestContext.ClassDef dtCls = ctx.classDefinition(immutableStart ? "datetimeimmutable" : "datetime");
        B1Object startObj = B1DateClasses.instantiateDate(ctx, dtCls, immutableStart, iso.start());
        B1Object endObj = iso.end() == null ? null
                : B1DateClasses.instantiateDate(ctx, dtCls, immutableStart, iso.end());
        B1DateState.IntervalObj intState = new B1DateState.IntervalObj();
        long[] dur = iso.duration();
        intState.rel.y = dur[0];
        intState.rel.m = dur[1];
        intState.rel.d = dur[2];
        intState.rel.h = dur[3];
        intState.rel.i = dur[4];
        intState.rel.s = dur[5];
        intState.initialized = true;
        B1Object intObj = B1DateClasses.instantiateWithState(ctx, ctx.classDefinition("dateinterval"), intState);
        try {
            p.setStart(startObj);
            p.setCurrent(null);
            p.setEnd(endObj);
            p.setInterval(intObj);
            p.includeStartDate = (options & EXCLUDE_START_DATE) == 0;
            p.includeEndDate = (options & INCLUDE_END_DATE) != 0;
            p.recurrences = iso.recurrences() + (p.includeStartDate ? 1L : 0L) + (p.includeEndDate ? 1L : 0L);
            p.initialized = true;
        } finally {
            B1Object.release(ctx, startObj);
            B1Object.release(ctx, endObj);
            B1Object.release(ctx, intObj);
        }
    }

    // ------------------------------------------------------------------ iterator protocol

    private static void iterRewind(B1RequestContext ctx, B1DateState.PeriodIterObj it) {
        B1DateState.PeriodObj p = periodState(ctx, it.periodObject);
        B1DateState.DateObj startDate = (B1DateState.DateObj) B1DateState.of(p.start);
        B1DateState.IntervalObj interval = (B1DateState.IntervalObj) B1DateState.of(p.interval);
        DateTimeCore.Value val = startDate.value;
        if (!p.includeStartDate) {
            val = DateTimeCore.stepPeriod(ctx.builtins().host, val, interval.rel);
        }
        it.index = 0;
        applyPeriodStep(ctx, it, p, startDate, val);
    }

    private static void iterNext(B1RequestContext ctx, B1DateState.PeriodIterObj it) {
        B1DateState.PeriodObj p = periodState(ctx, it.periodObject);
        B1DateState.DateObj startDate = (B1DateState.DateObj) B1DateState.of(p.start);
        B1DateState.IntervalObj interval = (B1DateState.IntervalObj) B1DateState.of(p.interval);
        DateTimeCore.Value base = p.current != null && B1DateState.of(p.current) instanceof B1DateState.DateObj curDate
                ? curDate.value : startDate.value;
        DateTimeCore.Value nextVal = DateTimeCore.stepPeriod(ctx.builtins().host, base, interval.rel);
        it.index++;
        applyPeriodStep(ctx, it, p, startDate, nextVal);
    }

    private static void applyPeriodStep(B1RequestContext ctx, B1DateState.PeriodIterObj it,
                                        B1DateState.PeriodObj p, B1DateState.DateObj startDate,
                                        DateTimeCore.Value val) {
        boolean imm = startDate.immutable;
        B1RequestContext.ClassDef yieldCls = ctx.classDefinition(imm ? "datetimeimmutable" : "datetime");
        B1Object made = B1DateClasses.instantiateDate(ctx, yieldCls, imm, val);
        try {
            p.setCurrent(made);
            it.setCurrentYielded(made);
        } finally {
            B1Object.release(ctx, made);
        }
        if (p.end == null) {
            it.valid = it.index < p.recurrences;
            return;
        }
        DateTimeCore.Value endVal = ((B1DateState.DateObj) B1DateState.of(p.end)).value;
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
        out.put(ctx, B1Bytes.ofUtf8("start"), p.start);
        out.put(ctx, B1Bytes.ofUtf8("current"), p.current);
        out.put(ctx, B1Bytes.ofUtf8("end"), p.end);
        out.put(ctx, B1Bytes.ofUtf8("interval"), p.interval);
        out.put(ctx, B1Bytes.ofUtf8("recurrences"), p.recurrences);
        out.put(ctx, B1Bytes.ofUtf8("include_start_date"), p.includeStartDate);
        out.put(ctx, B1Bytes.ofUtf8("include_end_date"), p.includeEndDate);
        B1DateClasses.appendUserPropertiesToSerialize(ctx, self, out);
        return out;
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
                || !(c == null || c instanceof B1Object co && B1DateState.of(co) instanceof B1DateState.DateObj cd && cd.initialized)
                || !(e == null || e instanceof B1Object eo && B1DateState.of(eo) instanceof B1DateState.DateObj ed && ed.initialized)
                || !(iv instanceof B1Object ivObj && B1DateState.of(ivObj) instanceof B1DateState.IntervalObj id && id.initialized)
                || !(rec instanceof Long recVal) || !(incS instanceof Boolean incStart) || !(incE instanceof Boolean incEnd)) {
            throw invalidPeriodSerialization(ctx);
        }
        p.setStart(startObj);
        p.setCurrent((B1Object) c);
        p.setEnd((B1Object) e);
        p.setInterval(ivObj);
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
