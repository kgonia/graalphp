package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.CoreArgs;
import pl.codeloom.php.core.DateCore;
import pl.codeloom.php.core.DateTimeCore;
import pl.codeloom.php.core.Timelib;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ext/date's OOP classes on B1 (DateTime, DateTimeImmutable, DateTimeZone, DateInterval, and routing to
 * {@link B1DatePeriod}), backed by {@link DateTimeCore} and {@link DateCore}.
 */
final class B1DateClasses {
    private B1DateClasses() {
    }

    // DateTime & DateTimeImmutable method kinds
    static final int DT_CONSTRUCT = 1, DT_FORMAT = 2, DT_MODIFY = 3, DT_ADD = 4, DT_SUB = 5,
            DT_GET_TZ = 6, DT_SET_TZ = 7, DT_GET_OFFSET = 8, DT_GET_US = 9, DT_SET_US = 10,
            DT_SET_TIME = 11, DT_SET_DATE = 12, DT_SET_ISODATE = 13, DT_SET_TS = 14, DT_GET_TS = 15,
            DT_DIFF = 16, DT_FROM_FORMAT = 17, DT_FROM_TS = 18, DT_FROM_INTERFACE = 19,
            DT_FROM_IMMUTABLE = 20, DT_FROM_MUTABLE = 21, DT_LAST_ERRORS = 22,
            DT_SERIALIZE = 23, DT_UNSERIALIZE = 24, DT_WAKEUP = 25, DT_SET_STATE = 26;

    // DateTimeZone method kinds
    static final int TZ_CONSTRUCT = 50, TZ_GET_NAME = 51, TZ_GET_OFFSET = 52, TZ_GET_TRANSITIONS = 53,
            TZ_GET_LOCATION = 54, TZ_LIST_ABBR = 55, TZ_LIST_IDS = 56,
            TZ_SERIALIZE = 57, TZ_UNSERIALIZE = 58, TZ_WAKEUP = 59, TZ_SET_STATE = 60;

    // DateInterval method kinds
    static final int DI_CONSTRUCT = 80, DI_FROM_STRING = 81, DI_FORMAT = 82,
            DI_SERIALIZE = 83, DI_UNSERIALIZE = 84, DI_WAKEUP = 85, DI_SET_STATE = 86;

    private static final byte[] NOW_BYTES = {'n', 'o', 'w'};
    private static final byte[] SERIALIZE_DATE_FORMAT = {'Y', '-', 'm', '-', 'd', ' ', 'H', ':', 'i', ':', 's', '.', 'u'};

    static void registerClasses(B1BuiltinRegistry.Builder b) {
        b.addClass("DateTime", () -> dateTimeClass(false));
        b.addClass("DateTimeImmutable", () -> dateTimeClass(true));
        b.addClass("DateTimeZone", B1DateClasses::dateTimeZoneClass);
        b.addClass("DateInterval", B1DateClasses::dateIntervalClass);
        b.addClass("DatePeriod", B1DatePeriod::periodClass);
        b.addClass("InternalIterator", B1DatePeriod::internalIteratorClass);
    }

    /** Whether new Class allocates a B1InternalObject carrying a B1DateState (including user subclasses). */
    static boolean needsDateState(B1RequestContext.ClassDef cls) {
        return (cls.link().kindFlags & B1Linkage.KIND_DATE_STATE) != 0;
    }

    /** Whether a builtin class is one of ext/date's serializable classes (B1CoreHost#serialFlags). */
    static boolean isSerializableDateBuiltin(String lower) {
        return switch (lower) {
            case "datetime", "datetimeimmutable", "datetimezone", "dateinterval", "dateperiod" -> true;
            default -> false;
        };
    }

    /** Whether a builtin class deprecates dynamic properties under PHP 8.2+. */
    static boolean deprecatesDynamicProperties(String lower) {
        return isSerializableDateBuiltin(lower);
    }

    static B1DateState newUninitState(B1RequestContext ctx, B1RequestContext.ClassDef cls) {
        int kinds = cls.link().kindFlags;
        if ((kinds & B1Linkage.KIND_DATETIME_IMMUTABLE) != 0) return new B1DateState.DateObj(true);
        if ((kinds & B1Linkage.KIND_DATETIME) != 0) return new B1DateState.DateObj(false);
        if ((kinds & B1Linkage.KIND_DATETIMEZONE) != 0) return new B1DateState.ZoneObj();
        if ((kinds & B1Linkage.KIND_DATEINTERVAL) != 0) return new B1DateState.IntervalObj();
        if ((kinds & B1Linkage.KIND_DATEPERIOD) != 0) return new B1DateState.PeriodObj(ctx);
        throw ctx.error("Error", "Cannot manually construct InternalIterator");
    }

    static B1Object instantiateWithState(B1RequestContext ctx, B1RequestContext.ClassDef cls, B1DateState state) {
        int flags = cls.link().flags;
        if ((flags & (B1Linkage.ABSTRACT | B1Linkage.INTERFACE | B1Linkage.TRAIT)) != 0) {
            throw ctx.error("Error", "Cannot instantiate " + ((flags & B1Linkage.INTERFACE) != 0 ? "interface "
                    : (flags & B1Linkage.TRAIT) != 0 ? "trait " : "abstract class ") + cls.name());
        }
        ctx.updateStatics(cls);
        B1InternalObject obj = new B1InternalObject(ctx, ctx.acquireObjectId(), cls.lower(), cls, state);
        if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) ctx.track(obj);
        return obj;
    }

    static B1Object instantiateDate(B1RequestContext ctx, B1RequestContext.ClassDef cls, boolean immutable,
                                    DateTimeCore.Value value) {
        return instantiateWithState(ctx, cls, new B1DateState.DateObj(immutable, value));
    }

    /** Clones an internal Date* object (including user subclass properties), without checking __clone visibility. */
    static Object cloneDateInternal(B1RequestContext ctx, B1Object source) {
        B1DateState state = B1DateState.of(source);
        if (state == null) return ctx.cloneValue(source);
        B1RequestContext.ClassDef cls = source.definition();
        B1InternalObject copy = new B1InternalObject(ctx, ctx.acquireObjectId(), source.type, cls,
                state.copyState(ctx));
        if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) ctx.track(copy);
        source.copyMembers(ctx, copy);
        return copy;
    }

    private static B1Object cloneImmutableWith(B1RequestContext ctx, B1Object self, DateTimeCore.Value next) {
        B1RequestContext.ClassDef cls = self.definition();
        B1InternalObject copy = new B1InternalObject(ctx, ctx.acquireObjectId(), self.type, cls,
                new B1DateState.DateObj(true, next));
        if (cls.magic(B1Linkage.MAGIC_DESTRUCT)) ctx.track(copy);
        self.copyMembers(ctx, copy);
        B1Callable cloneHook = copy.method(ctx, "__clone");
        if (cloneHook != null) {
            boolean ro = copy.hasReadonly();
            if (ro) copy.setReinitable(true);
            try {
                B1Object.release(ctx, cloneHook.invoke0(ctx, copy));
            } catch (Throwable ex) {
                if (ro) copy.setReinitable(false);
                B1Thrown.propagate(B1Thrown.released(ctx, copy, ex));
                throw ex;
            }
            if (ro) copy.setReinitable(false);
        }
        return copy;
    }

    // ------------------------------------------------------------------ ClassDef factories

    private static B1RequestContext.ClassDef dateTimeClass(boolean imm) {
        String s = imm ? "datetimeimmutable" : "datetime";
        String c = imm ? "DateTimeImmutable" : "DateTime";
        Map<String, B1Callable> m = new LinkedHashMap<>();
        m.put("__construct", B1DateMethod.instance(s, c, "__construct", DT_CONSTRUCT, imm, 0, "datetime", "timezone"));
        m.put("__serialize", B1DateMethod.instance(s, c, "__serialize", DT_SERIALIZE, imm, 0));
        m.put("__unserialize", B1DateMethod.instance(s, c, "__unserialize", DT_UNSERIALIZE, imm, 1, "data"));
        m.put("__wakeup", B1DateMethod.instance(s, c, "__wakeup", DT_WAKEUP, imm, 0));
        m.put("__set_state", B1DateMethod.staticMethod(s, c, "__set_state", DT_SET_STATE, imm, false, 1, "array"));
        if (!imm) {
            m.put("createfromimmutable", B1DateMethod.staticMethod(s, c, "createFromImmutable", DT_FROM_IMMUTABLE,
                    false, true, 1, "object"));
            m.put("createfrominterface", B1DateMethod.staticMethod(s, c, "createFromInterface", DT_FROM_INTERFACE,
                    false, true, 1, "object"));
        }
        m.put("createfromformat", B1DateMethod.staticMethod(s, c, "createFromFormat", DT_FROM_FORMAT, imm, true, 2,
                "format", "datetime", "timezone"));
        m.put("createfromtimestamp", B1DateMethod.staticMethod(s, c, "createFromTimestamp", DT_FROM_TS, imm, true, 1,
                "timestamp"));
        m.put("getlasterrors", B1DateMethod.staticMethod(s, c, "getLastErrors", DT_LAST_ERRORS, imm, false, 0));
        m.put("format", B1DateMethod.instance(s, c, "format", DT_FORMAT, imm, 1, "format"));
        m.put("gettimezone", B1DateMethod.instance(s, c, "getTimezone", DT_GET_TZ, imm, 0));
        m.put("getoffset", B1DateMethod.instance(s, c, "getOffset", DT_GET_OFFSET, imm, 0));
        m.put("gettimestamp", B1DateMethod.instance(s, c, "getTimestamp", DT_GET_TS, imm, 0));
        m.put("getmicrosecond", B1DateMethod.instance(s, c, "getMicrosecond", DT_GET_US, imm, 0));
        m.put("diff", B1DateMethod.instance(s, c, "diff", DT_DIFF, imm, 1, "targetObject", "absolute"));
        m.put("modify", mutator(s, c, "modify", DT_MODIFY, imm, 1, "modifier"));
        m.put("add", mutator(s, c, "add", DT_ADD, imm, 1, "interval"));
        m.put("sub", mutator(s, c, "sub", DT_SUB, imm, 1, "interval"));
        m.put("settimezone", mutator(s, c, "setTimezone", DT_SET_TZ, imm, 1, "timezone"));
        m.put("settime", mutator(s, c, "setTime", DT_SET_TIME, imm, 2, "hour", "minute", "second", "microsecond"));
        m.put("setdate", mutator(s, c, "setDate", DT_SET_DATE, imm, 3, "year", "month", "day"));
        m.put("setisodate", mutator(s, c, "setISODate", DT_SET_ISODATE, imm, 2, "year", "week", "dayOfWeek"));
        m.put("settimestamp", mutator(s, c, "setTimestamp", DT_SET_TS, imm, 1, "timestamp"));
        m.put("setmicrosecond", mutator(s, c, "setMicrosecond", DT_SET_US, imm, 1, "microsecond"));
        if (imm) {
            m.put("createfrommutable", B1DateMethod.staticMethod(s, c, "createFromMutable", DT_FROM_MUTABLE,
                    true, true, 1, "object"));
            m.put("createfrominterface", B1DateMethod.staticMethod(s, c, "createFromInterface", DT_FROM_INTERFACE,
                    true, true, 1, "object"));
        }
        Set<String> ifaces = Set.of("datetimeinterface");
        B1Linkage link = B1Linkage.plain(c, ifaces, m, B1Linkage.dateTimeInterfaceConstants());
        return new B1RequestContext.ClassDef(c, List.of(), m, Map.of(), Map.of(), null, ifaces, false, null, link);
    }

    private static B1DateMethod mutator(String s, String c, String name, int kind, boolean imm, int min,
                                        String... params) {
        return imm ? B1DateMethod.noDiscard(s, c, name, kind, min, params)
                : B1DateMethod.instance(s, c, name, kind, false, min, params);
    }

    private static B1RequestContext.ClassDef dateTimeZoneClass() {
        String s = "datetimezone", c = "DateTimeZone";
        Map<String, B1Callable> m = new LinkedHashMap<>();
        m.put("__construct", B1DateMethod.instance(s, c, "__construct", TZ_CONSTRUCT, false, 1, "timezone"));
        m.put("getname", B1DateMethod.instance(s, c, "getName", TZ_GET_NAME, false, 0));
        m.put("getoffset", B1DateMethod.instance(s, c, "getOffset", TZ_GET_OFFSET, false, 1, "datetime"));
        m.put("gettransitions", B1DateMethod.instance(s, c, "getTransitions", TZ_GET_TRANSITIONS, false, 0,
                "timestampBegin", "timestampEnd"));
        m.put("getlocation", B1DateMethod.instance(s, c, "getLocation", TZ_GET_LOCATION, false, 0));
        m.put("listabbreviations", B1DateMethod.staticMethod(s, c, "listAbbreviations", TZ_LIST_ABBR, false, false, 0));
        m.put("listidentifiers", B1DateMethod.staticMethod(s, c, "listIdentifiers", TZ_LIST_IDS, false, false, 0,
                "timezoneGroup", "countryCode"));
        m.put("__serialize", B1DateMethod.instance(s, c, "__serialize", TZ_SERIALIZE, false, 0));
        m.put("__unserialize", B1DateMethod.instance(s, c, "__unserialize", TZ_UNSERIALIZE, false, 1, "data"));
        m.put("__wakeup", B1DateMethod.instance(s, c, "__wakeup", TZ_WAKEUP, false, 0));
        m.put("__set_state", B1DateMethod.staticMethod(s, c, "__set_state", TZ_SET_STATE, false, false, 1, "array"));

        Object[][] rawConsts = {
                {"AFRICA", 1L}, {"AMERICA", 2L}, {"ANTARCTICA", 4L}, {"ARCTIC", 8L}, {"ASIA", 16L},
                {"ATLANTIC", 32L}, {"AUSTRALIA", 64L}, {"EUROPE", 128L}, {"INDIAN", 256L}, {"PACIFIC", 512L},
                {"UTC", 1024L}, {"ALL", 2047L}, {"ALL_WITH_BC", 4095L}, {"PER_COUNTRY", 4096L}};
        Map<String, B1Linkage.ConstDef> consts = new LinkedHashMap<>();
        for (Object[] entry : rawConsts) {
            String k = (String) entry[0];
            consts.put(k, new B1Linkage.ConstDef(k, s, c, 1, false, entry[1], null));
        }
        B1Linkage link = B1Linkage.plain(c, Set.of(), m, Collections.unmodifiableMap(consts));
        return new B1RequestContext.ClassDef(c, List.of(), m, Map.of(), Map.of(), null, Set.of(), false, null, link);
    }

    private static B1RequestContext.ClassDef dateIntervalClass() {
        String s = "dateinterval", c = "DateInterval";
        Map<String, B1Callable> m = new LinkedHashMap<>();
        m.put("__construct", B1DateMethod.instance(s, c, "__construct", DI_CONSTRUCT, false, 1, "duration"));
        m.put("createfromdatestring", B1DateMethod.staticMethod(s, c, "createFromDateString", DI_FROM_STRING,
                false, false, 1, "datetime"));
        m.put("format", B1DateMethod.instance(s, c, "format", DI_FORMAT, false, 1, "format"));
        m.put("__serialize", B1DateMethod.instance(s, c, "__serialize", DI_SERIALIZE, false, 0));
        m.put("__unserialize", B1DateMethod.instance(s, c, "__unserialize", DI_UNSERIALIZE, false, 1, "data"));
        m.put("__wakeup", B1DateMethod.instance(s, c, "__wakeup", DI_WAKEUP, false, 0));
        m.put("__set_state", B1DateMethod.staticMethod(s, c, "__set_state", DI_SET_STATE, false, false, 1, "array"));
        B1Linkage link = B1Linkage.plain(c, Set.of(), m);
        return new B1RequestContext.ClassDef(c, List.of(), m, Map.of(), Map.of(), null, Set.of(), false, null, link);
    }

    // ------------------------------------------------------------------ dispatch

    static void warnNoDiscard(B1RequestContext ctx, B1DateMethod m) {
        ctx.diagnostic("Warning", "The return value of method " + m.display
                + "() should either be used or intentionally ignored by casting it as (void), as "
                + m.display + "() does not modify the object itself");
    }

    private static boolean isCounted(Object v) {
        return v instanceof B1Counted || v instanceof pl.codeloom.php.core.PhpResource;
    }

    static byte[] stringArg(B1RequestContext ctx, B1DateMethod m, int index, Object value, String type) {
        if (value instanceof B1Bytes b) return b.raw();
        if (value == B1Callable.OMITTED || value == null && type.charAt(0) == '?') return null;
        return CoreArgs.string(ctx.builtins().host, value, m.display, index + 1, m.paramName(index), type);
    }

    private static void checkRequired(B1RequestContext ctx, B1DateMethod m, Object a, Object b, Object c, Object d) {
        int min = m.min;
        if (a == B1Callable.OMITTED) throw omittedError(ctx, m, 0);
        if (min <= 1) return;
        if (b == B1Callable.OMITTED) throw omittedError(ctx, m, 1);
        if (min <= 2) return;
        if (c == B1Callable.OMITTED) throw omittedError(ctx, m, 2);
        if (min > 3 && d == B1Callable.OMITTED) throw omittedError(ctx, m, 3);
    }

    private static B1Thrown omittedError(B1RequestContext ctx, B1DateMethod m, int index) {
        return ctx.error("ArgumentCountError", m.display + "(): Argument #" + (index + 1) + " ($"
                + m.paramName(index) + ") not passed");
    }

    static Object dispatch(B1RequestContext ctx, B1DateMethod m, B1Object self, int count,
                           Object a, Object b, Object c, Object d) {
        B1Frame caller = ctx.frame();
        if (caller != null && caller.takeDiscard(m) && m.noDiscard) {
            warnNoDiscard(ctx, m);
        }
        B1RequestContext.ClassDef called = m.usesCalled ? ctx.classRuntime.takeStaticCalled(self, m.scope) : null;
        if (count < m.min || count > m.arity()) {
            throw m.arityError(ctx, count);
        }
        if (m.min > 0) {
            checkRequired(ctx, m, a, b, c, d);
        }
        if ((count == 0 || !isCounted(a))
                && (count <= 1 || !isCounted(b))
                && (count <= 2 || !isCounted(c))
                && (count <= 3 || !isCounted(d))) {
            return execute(ctx, m, self, called, count, a, b, c, d);
        }
        return dispatchHeld(ctx, m, self, called, count, a, b, c, d);
    }

    private static Object execute(B1RequestContext ctx, B1DateMethod m, B1Object self,
                                  B1RequestContext.ClassDef called, int count,
                                  Object a, Object b, Object c, Object d) {
        int kind = m.kind;
        if (kind < TZ_CONSTRUCT) return executeDateTime(ctx, m, self, called, a, b, c, d);
        if (kind < DI_CONSTRUCT) return executeZone(ctx, m, self, called, a, b);
        if (kind < B1DatePeriod.P_CONSTRUCT) return executeInterval(ctx, m, self, called, a);
        return B1DatePeriod.execute(ctx, m, self, called, count, a, b, c, d);
    }

    private static boolean convertsCounted(int kind, int count, Object a, Object b) {
        if (count > 0 && isCounted(a)) {
            switch (kind) {
                case DT_CONSTRUCT, DT_FORMAT, DT_MODIFY, DT_FROM_FORMAT,
                     TZ_CONSTRUCT,
                     DI_CONSTRUCT, DI_FROM_STRING, DI_FORMAT,
                     B1DatePeriod.P_FROM_ISO:
                    return true;
                case B1DatePeriod.P_CONSTRUCT:
                    if (count <= 2) return true;
                    break;
                default:
                    break;
            }
        }
        if (count > 1 && isCounted(b)) {
            return kind == DT_FROM_FORMAT || kind == TZ_LIST_IDS;
        }
        return false;
    }

    private static Object dispatchHeld(B1RequestContext ctx, B1DateMethod m, B1Object self,
                                       B1RequestContext.ClassDef called, int count,
                                       Object a, Object b, Object c, Object d) {
        if (convertsCounted(m.kind, count, a, b)) {
            return dispatchConverting(ctx, m, self, called, count, a, b, c, d);
        }
        if (count > 0) B1Object.retain(a);
        if (count > 1) B1Object.retain(b);
        if (count > 2) B1Object.retain(c);
        if (count > 3) B1Object.retain(d);
        Object result = null;
        Throwable pending = null;
        try {
            result = execute(ctx, m, self, called, count, a, b, c, d);
        } catch (Throwable ex) {
            pending = ex;
        }
        if (count > 0) pending = B1Thrown.released(ctx, a, pending);
        if (count > 1) pending = B1Thrown.released(ctx, b, pending);
        if (count > 2) pending = B1Thrown.released(ctx, c, pending);
        if (count > 3) pending = B1Thrown.released(ctx, d, pending);
        if (pending != null) {
            B1Thrown.propagate(B1Thrown.released(ctx, result, pending));
        }
        return result;
    }

    /**
     * Rare path where a counted object is passed to a string parameter: releases the converted slot immediately after
     * ZPP's __toString() (matching zend_parse_arg_str_weak's OBJ_RELEASE) using only stack locals (zero allocation).
     */
    private static Object dispatchConverting(B1RequestContext ctx, B1DateMethod m, B1Object self,
                                             B1RequestContext.ClassDef called, int count,
                                             Object a, Object b, Object c, Object d) {
        if (count > 0) B1Object.retain(a);
        if (count > 1) B1Object.retain(b);
        if (count > 2) B1Object.retain(c);
        if (count > 3) B1Object.retain(d);
        Object result = null;
        Throwable pending = null;
        try {
            B1CoreHost host = ctx.builtins().host;
            result = switch (m.kind) {
                case DT_CONSTRUCT -> {
                    B1DateState.DateObj dt = requireDateObj(ctx, self);
                    byte[] raw = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    constructDateTime(ctx, m, dt, stripTrailingAfterNul(raw), b);
                    yield null;
                }
                case DT_FORMAT -> {
                    B1DateState.DateObj dt = dateState(ctx, self);
                    byte[] fmt = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    yield B1Bytes.wrap(DateTimeCore.formatBytes(host, fmt, dt.value));
                }
                case DT_MODIFY -> {
                    B1DateState.DateObj dt = dateState(ctx, self);
                    byte[] mod = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    yield modifyDateTime(ctx, m, self, dt, mod);
                }
                case DT_FROM_FORMAT -> {
                    byte[] fmt = stringArg(ctx, m, 0, a, "string");
                    if (isCounted(a)) {
                        Object old = a;
                        a = null;
                        B1Object.release(ctx, old);
                    }
                    byte[] dtBytes = stringArg(ctx, m, 1, b, "string");
                    if (isCounted(b)) {
                        Object old = b;
                        b = null;
                        B1Object.release(ctx, old);
                    }
                    yield createFromFormat(ctx, m, called, fmt, dtBytes, c);
                }
                case TZ_CONSTRUCT -> {
                    B1DateState.ZoneObj tz = requireZoneObj(ctx, self);
                    byte[] nameBytes = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    constructZone(ctx, m, tz, nameBytes);
                    yield null;
                }
                case TZ_LIST_IDS -> {
                    long group = a == B1Callable.OMITTED ? 2047L
                            : CoreArgs.integer(host, a, m.display, 1, "timezoneGroup");
                    byte[] country = CoreArgs.string(host, b, m.display, 2, m.paramName(1), "?string");
                    Object old = b;
                    b = null;
                    B1Object.release(ctx, old);
                    yield DateCore.identifiers(host, m.display, group, country);
                }
                case DI_CONSTRUCT -> {
                    B1DateState.IntervalObj iv = requireIntervalObj(ctx, self);
                    byte[] dur = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    constructInterval(ctx, iv, dur);
                    yield null;
                }
                case DI_FROM_STRING -> {
                    byte[] dtBytes = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    yield intervalFromString(ctx, dtBytes);
                }
                case DI_FORMAT -> {
                    B1DateState.IntervalObj iv = intervalState(ctx, self);
                    byte[] fmt = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    yield formatInterval(iv, fmt);
                }
                case B1DatePeriod.P_CONSTRUCT -> {
                    B1DateState.PeriodObj p = B1DatePeriod.requirePeriodObj(ctx, self);
                    B1DatePeriod.checkIsoConstructArgs(ctx, count, a, b);
                    byte[] spec = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    B1DatePeriod.constructFromIsoBytes(ctx, m, p, spec, b);
                    yield null;
                }
                case B1DatePeriod.P_FROM_ISO -> {
                    byte[] spec = CoreArgs.string(host, a, m.display, 1, m.paramName(0), "string");
                    Object old = a;
                    a = null;
                    B1Object.release(ctx, old);
                    yield B1DatePeriod.createFromIsoBytes(ctx, m, called, spec, b);
                }
                default -> throw new IllegalStateException("unexpected converting date method " + m.kind);
            };
        } catch (Throwable ex) {
            pending = ex;
        }
        if (count > 0) pending = B1Thrown.released(ctx, a, pending);
        if (count > 1) pending = B1Thrown.released(ctx, b, pending);
        if (count > 2) pending = B1Thrown.released(ctx, c, pending);
        if (count > 3) pending = B1Thrown.released(ctx, d, pending);
        if (pending != null) {
            B1Thrown.propagate(B1Thrown.released(ctx, result, pending));
        }
        return result;
    }

    // ------------------------------------------------------------------ DateTime & DateTimeImmutable

    private static B1DateState.DateObj dateState(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.DateObj dt)) {
            throw ctx.error("DateObjectError", "Object of type " + ctx.typeName(self) + " is not a DateTimeInterface");
        }
        dt.checkInitialized(ctx, self);
        return dt;
    }

    private static Object withDate(B1RequestContext ctx, B1DateMethod m, B1Object self, B1DateState.DateObj dt,
                                   DateTimeCore.Value next) {
        if (m.immutable || dt.immutable) {
            return cloneImmutableWith(ctx, self, next);
        }
        dt.value = next;
        dt.initialized = true;
        return B1Object.retain(self);
    }

    private static B1DateState.DateObj requireDateObj(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.DateObj dt)) {
            throw ctx.error("DateObjectError", "Invalid DateTime object");
        }
        return dt;
    }

    private static void constructDateTime(B1RequestContext ctx, B1DateMethod m, B1DateState.DateObj dt,
                                          byte[] timeBytes, Object tzArg) {
        String zone = optionalTimezoneArg(ctx, m.display, tzArg, 2, "timezone");
        Object res = DateTimeCore.initialize(ctx.builtins().host, timeBytes, null, zone);
        if (res instanceof String err) {
            throw ctx.error("DateMalformedStringException", err);
        }
        dt.value = (DateTimeCore.Value) res;
        dt.initialized = true;
    }

    private static Object modifyDateTime(B1RequestContext ctx, B1DateMethod m, B1Object self,
                                         B1DateState.DateObj dt, byte[] rawMod) {
        byte[] mod = stripTrailingAfterNul(rawMod);
        Object res = DateTimeCore.modify(ctx.builtins().host, dt.value, mod);
        if (res instanceof String err) {
            throw ctx.error("DateMalformedStringException", m.display + "(): " + err);
        }
        return withDate(ctx, m, self, dt, (DateTimeCore.Value) res);
    }

    private static Object createFromFormat(B1RequestContext ctx, B1DateMethod m, B1RequestContext.ClassDef called,
                                           byte[] rawFmt, byte[] dtBytes, Object tzArg) {
        byte[] fmt = stripTrailingAfterNul(rawFmt);
        checkNoNullBytes(ctx, m.display, dtBytes, 2, "datetime");
        String zone = optionalTimezoneArg(ctx, m.display, tzArg, 3, "timezone");
        Object res = DateTimeCore.initialize(ctx.builtins().host, dtBytes, fmt, zone);
        if (!(res instanceof DateTimeCore.Value val)) {
            return Boolean.FALSE;
        }
        return instantiateDate(ctx, called, m.immutable, val);
    }

    private static Object executeDateTime(B1RequestContext ctx, B1DateMethod m, B1Object self,
                                          B1RequestContext.ClassDef called,
                                          Object a, Object b, Object c, Object d) {
        B1CoreHost host = ctx.builtins().host;
        return switch (m.kind) {
            case DT_CONSTRUCT -> {
                B1DateState.DateObj dt = requireDateObj(ctx, self);
                byte[] timeBytes = a == B1Callable.OMITTED ? NOW_BYTES
                        : stripTrailingAfterNul(stringArg(ctx, m, 0, a, "string"));
                constructDateTime(ctx, m, dt, timeBytes, b);
                yield null;
            }
            case DT_FORMAT -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                byte[] fmt = stringArg(ctx, m, 0, a, "string");
                yield B1Bytes.wrap(DateTimeCore.formatBytes(host, fmt, dt.value));
            }
            case DT_GET_TS -> dateState(ctx, self).value.sse();
            case DT_GET_US -> dateState(ctx, self).value.us();
            case DT_GET_OFFSET -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                yield DateTimeCore.offset(host, dt.value.zone(), dt.value.sse());
            }
            case DT_GET_TZ -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                yield instantiateWithState(ctx, ctx.classDefinition("datetimezone"),
                        new B1DateState.ZoneObj(dt.value.zone()));
            }
            case DT_SET_TZ -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                String z = requiredTimezoneArg(ctx, m.display, a, 1, "timezone");
                yield withDate(ctx, m, self, dt, new DateTimeCore.Value(dt.value.sse(), dt.value.us(), z));
            }
            case DT_SET_TS -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                long ts = CoreArgs.integer(host, a, m.display, 1, "timestamp");
                yield withDate(ctx, m, self, dt, new DateTimeCore.Value(ts, 0, dt.value.zone()));
            }
            case DT_SET_US -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                long us = CoreArgs.integer(host, a, m.display, 1, "microsecond");
                if (us < 0 || us > 999_999L) {
                    throw ctx.error("DateRangeError", m.display
                            + "(): Argument #1 ($microsecond) must be between 0 and 999999, " + us + " given");
                }
                yield withDate(ctx, m, self, dt, new DateTimeCore.Value(dt.value.sse(), us, dt.value.zone()));
            }
            case DT_SET_DATE -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                long y = CoreArgs.integer(host, a, m.display, 1, "year");
                long mo = CoreArgs.integer(host, b, m.display, 2, "month");
                long dy = CoreArgs.integer(host, c, m.display, 3, "day");
                yield withDate(ctx, m, self, dt, DateTimeCore.setDate(host, dt.value, y, mo, dy));
            }
            case DT_SET_ISODATE -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                long y = CoreArgs.integer(host, a, m.display, 1, "year");
                long w = CoreArgs.integer(host, b, m.display, 2, "week");
                long dow = c == B1Callable.OMITTED ? 1L
                        : CoreArgs.integer(host, c, m.display, 3, "dayOfWeek");
                yield withDate(ctx, m, self, dt, DateTimeCore.setISODate(host, dt.value, y, w, dow));
            }
            case DT_SET_TIME -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                long h = CoreArgs.integer(host, a, m.display, 1, "hour");
                long mi = CoreArgs.integer(host, b, m.display, 2, "minute");
                long s = c == B1Callable.OMITTED ? 0L
                        : CoreArgs.integer(host, c, m.display, 3, "second");
                long us = d == B1Callable.OMITTED ? 0L
                        : CoreArgs.integer(host, d, m.display, 4, "microsecond");
                yield withDate(ctx, m, self, dt, DateTimeCore.setTime(host, dt.value, h, mi, s, us));
            }
            case DT_MODIFY -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                byte[] mod = stringArg(ctx, m, 0, a, "string");
                yield modifyDateTime(ctx, m, self, dt, mod);
            }
            case DT_ADD, DT_SUB -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                B1DateState.IntervalObj iv = requiredIntervalArg(ctx, m.display, a, 1, "interval");
                DateTimeCore.Value next = DateTimeCore.addRel(host, dt.value, iv.rel, iv.hasDays,
                        m.kind == DT_ADD ? 1 : -1);
                if (next == null) {
                    throw ctx.error("DateInvalidOperationException",
                            m.display + "(): Only non-special relative time specifications are supported for subtraction");
                }
                yield withDate(ctx, m, self, dt, next);
            }
            case DT_DIFF -> {
                B1DateState.DateObj dt = dateState(ctx, self);
                B1DateState.DateObj target = requiredDateInterfaceArg(ctx, m.display, a, 1, "targetObject");
                boolean abs = b != B1Callable.OMITTED
                        && CoreArgs.bool(host, b, m.display, 2, "absolute");
                yield makeDiffInterval(ctx, host, dt.value, target.value, abs);
            }
            case DT_FROM_FORMAT -> {
                byte[] fmt = stringArg(ctx, m, 0, a, "string");
                byte[] dtBytes = stringArg(ctx, m, 1, b, "string");
                yield createFromFormat(ctx, m, called, fmt, dtBytes, c);
            }
            case DT_FROM_TS -> {
                Number num = CoreArgs.intOrFloat(host, a, m.display, 1, "timestamp");
                DateTimeCore.Value val = DateTimeCore.fromTimestamp(host, m.display, num);
                yield instantiateDate(ctx, called, m.immutable, val);
            }
            case DT_FROM_INTERFACE -> {
                B1DateState.DateObj src = requiredDateInterfaceArg(ctx, m.display, a, 1, "object");
                yield instantiateDate(ctx, called, m.immutable, src.value);
            }
            case DT_FROM_IMMUTABLE -> {
                B1DateState.DateObj src = requiredSpecificDateArg(ctx, m.display, a, 1, "object", true);
                yield instantiateDate(ctx, called, false, src.value);
            }
            case DT_FROM_MUTABLE -> {
                B1DateState.DateObj src = requiredSpecificDateArg(ctx, m.display, a, 1, "object", false);
                yield instantiateDate(ctx, called, true, src.value);
            }
            case DT_LAST_ERRORS -> DateTimeCore.lastErrors(host);
            case DT_SERIALIZE -> serializeDateTime(ctx, self);
            case DT_UNSERIALIZE -> {
                unserializeDateTime(ctx, m, self, a);
                yield null;
            }
            case DT_WAKEUP -> {
                deprecateWakeup(ctx, m.immutable ? "DateTimeImmutable" : "DateTime");
                wakeupDateTime(ctx, self, m.immutable);
                yield null;
            }
            case DT_SET_STATE -> setStateDateTime(ctx, m, called, a);
            default -> throw new IllegalStateException("unknown DateTime method " + m.kind);
        };
    }

    // ------------------------------------------------------------------ DateTimeZone

    private static B1DateState.ZoneObj requireZoneObj(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.ZoneObj tz)) {
            throw ctx.error("DateObjectError", "Invalid DateTimeZone object");
        }
        return tz;
    }

    private static void constructZone(B1RequestContext ctx, B1DateMethod m, B1DateState.ZoneObj tz, byte[] nameBytes) {
        checkNoNullBytes(ctx, m.display, nameBytes, 1, "timezone");
        String[] parsed = DateTimeCore.parseZoneResult(ctx.builtins().host, nameBytes);
        if (parsed[1] != null) {
            throw ctx.error("DateInvalidTimeZoneException", m.display + "(): " + parsed[1]);
        }
        tz.zone = parsed[0];
        tz.initialized = true;
    }

    private static B1DateState.ZoneObj zoneState(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.ZoneObj tz)) {
            throw ctx.error("DateObjectError", "Object of type " + ctx.typeName(self) + " is not a DateTimeZone");
        }
        tz.checkInitialized(ctx, self);
        return tz;
    }

    private static Object executeZone(B1RequestContext ctx, B1DateMethod m, B1Object self,
                                      B1RequestContext.ClassDef called, Object a, Object b) {
        B1CoreHost host = ctx.builtins().host;
        return switch (m.kind) {
            case TZ_CONSTRUCT -> {
                B1DateState.ZoneObj tz = requireZoneObj(ctx, self);
                byte[] nameBytes = stringArg(ctx, m, 0, a, "string");
                constructZone(ctx, m, tz, nameBytes);
                yield null;
            }
            case TZ_GET_NAME -> {
                B1DateState.ZoneObj tz = zoneState(ctx, self);
                yield B1Bytes.ofUtf8(DateTimeCore.displayName(tz.zone));
            }
            case TZ_GET_OFFSET -> {
                B1DateState.ZoneObj tz = zoneState(ctx, self);
                B1DateState.DateObj dt = requiredDateInterfaceArg(ctx, m.display, a, 1, "datetime");
                yield DateTimeCore.offset(host, tz.zone, dt.value.sse());
            }
            case TZ_GET_TRANSITIONS -> {
                B1DateState.ZoneObj tz = zoneState(ctx, self);
                long begin = a == B1Callable.OMITTED ? Long.MIN_VALUE
                        : CoreArgs.integer(host, a, m.display, 1, "timestampBegin");
                long end = b == B1Callable.OMITTED ? 2147483647L
                        : CoreArgs.integer(host, b, m.display, 2, "timestampEnd");
                yield DateTimeCore.transitions(host, tz.zone, begin, end);
            }
            case TZ_GET_LOCATION -> DateTimeCore.location(host, zoneState(ctx, self).zone);
            case TZ_LIST_ABBR -> DateCore.abbreviations(host);
            case TZ_LIST_IDS -> {
                long group = a == B1Callable.OMITTED ? 2047L
                        : CoreArgs.integer(host, a, m.display, 1, "timezoneGroup");
                byte[] country = stringArg(ctx, m, 1, b, "?string");
                yield DateCore.identifiers(host, m.display, group, country);
            }
            case TZ_SERIALIZE -> serializeZone(ctx, self);
            case TZ_UNSERIALIZE -> {
                unserializeZone(ctx, m, self, a);
                yield null;
            }
            case TZ_WAKEUP -> {
                deprecateWakeup(ctx, "DateTimeZone");
                wakeupZone(ctx, self);
                yield null;
            }
            case TZ_SET_STATE -> setStateZone(ctx, m, called, a);
            default -> throw new IllegalStateException("unknown DateTimeZone method " + m.kind);
        };
    }

    // ------------------------------------------------------------------ DateInterval

    private static B1DateState.IntervalObj requireIntervalObj(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.IntervalObj iv)) {
            throw ctx.error("DateObjectError", "Invalid DateInterval object");
        }
        return iv;
    }

    private static void constructInterval(B1RequestContext ctx, B1DateState.IntervalObj iv, byte[] dur) {
        long[] parts = DateTimeCore.parseIsoDuration(dur);
        if (parts == null) {
            throw ctx.error("DateMalformedIntervalStringException",
                    "Unknown or bad format (" + new String(dur, StandardCharsets.ISO_8859_1) + ")");
        }
        iv.rel.clear();
        iv.rel.y = parts[0];
        iv.rel.m = parts[1];
        iv.rel.d = parts[2];
        iv.rel.h = parts[3];
        iv.rel.i = parts[4];
        iv.rel.s = parts[5];
        iv.hasDays = false;
        iv.fromString = false;
        iv.dateString = null;
        iv.initialized = true;
    }

    private static Object intervalFromString(B1RequestContext ctx, byte[] dtBytes) {
        Object parsed = DateTimeCore.parseRelativeInterval(ctx.builtins().host, dtBytes);
        if (parsed instanceof String err) {
            throw ctx.error("DateMalformedIntervalStringException", err);
        }
        B1DateState.IntervalObj iv = new B1DateState.IntervalObj();
        iv.rel.copyFrom((Timelib.Rel) parsed);
        iv.fromString = true;
        iv.dateString = B1Bytes.wrap(dtBytes.clone());
        iv.initialized = true;
        return instantiateWithState(ctx, ctx.classDefinition("dateinterval"), iv);
    }

    private static B1DateState.IntervalObj intervalState(B1RequestContext ctx, B1Object self) {
        if (!(B1DateState.of(self) instanceof B1DateState.IntervalObj iv)) {
            throw ctx.error("DateObjectError", "Object of type " + ctx.typeName(self) + " is not a DateInterval");
        }
        iv.checkInitialized(ctx, self);
        return iv;
    }

    private static Object executeInterval(B1RequestContext ctx, B1DateMethod m, B1Object self,
                                          B1RequestContext.ClassDef called, Object a) {
        return switch (m.kind) {
            case DI_CONSTRUCT -> {
                B1DateState.IntervalObj iv = requireIntervalObj(ctx, self);
                byte[] dur = stringArg(ctx, m, 0, a, "string");
                constructInterval(ctx, iv, dur);
                yield null;
            }
            case DI_FROM_STRING -> {
                byte[] dtBytes = stringArg(ctx, m, 0, a, "string");
                yield intervalFromString(ctx, dtBytes);
            }
            case DI_FORMAT -> {
                B1DateState.IntervalObj iv = intervalState(ctx, self);
                byte[] fmt = stringArg(ctx, m, 0, a, "string");
                yield formatInterval(iv, fmt);
            }
            case DI_SERIALIZE -> serializeInterval(ctx, self);
            case DI_UNSERIALIZE -> {
                unserializeInterval(ctx, m, self, a);
                yield null;
            }
            case DI_WAKEUP -> {
                deprecateWakeup(ctx, "DateInterval");
                wakeupInterval(ctx, self);
                yield null;
            }
            case DI_SET_STATE -> setStateInterval(ctx, m, called, a);
            default -> throw new IllegalStateException("unknown DateInterval method " + m.kind);
        };
    }

    static B1Bytes formatInterval(B1DateState.IntervalObj iv, byte[] fmt) {
        long us = iv.rel.us;
        StringBuilder out = new StringBuilder(fmt.length + 16);
        for (int i = 0; i < fmt.length; i++) {
            char c = (char) (fmt[i] & 0xff);
            if (c != '%') {
                out.append(c);
                continue;
            }
            if (++i >= fmt.length) {
                break;
            }
            char spec = (char) (fmt[i] & 0xff);
            switch (spec) {
                case 'Y' -> appendPad(out, (int) iv.rel.y, 2);
                case 'y' -> out.append((int) iv.rel.y);
                case 'M' -> appendPad(out, (int) iv.rel.m, 2);
                case 'm' -> out.append((int) iv.rel.m);
                case 'D' -> appendPad(out, (int) iv.rel.d, 2);
                case 'd' -> out.append((int) iv.rel.d);
                case 'H' -> appendPad(out, (int) iv.rel.h, 2);
                case 'h' -> out.append((int) iv.rel.h);
                case 'I' -> appendPad(out, (int) iv.rel.i, 2);
                case 'i' -> out.append((int) iv.rel.i);
                case 'S' -> appendPadLong(out, iv.rel.s, 2);
                case 's' -> out.append(iv.rel.s);
                case 'F' -> appendPadLong(out, us, 6);
                case 'f' -> out.append(us);
                case 'a' -> {
                    if (!iv.hasDays) out.append("(unknown)");
                    else out.append((int) iv.rel.days);
                }
                case 'r' -> {
                    if (iv.rel.invert != 0) out.append('-');
                }
                case 'R' -> out.append(iv.rel.invert != 0 ? '-' : '+');
                case '%' -> out.append('%');
                default -> out.append('%').append(spec);
            }
        }
        return B1Bytes.wrap(out.toString().getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void appendPad(StringBuilder out, int v, int width) {
        appendPadLong(out, v, width);
    }

    private static void appendPadLong(StringBuilder out, long v, int width) {
        String digits = v == Long.MIN_VALUE ? "9223372036854775808" : Long.toString(Math.abs(v));
        if (v < 0) out.append('-');
        for (int i = digits.length() + (v < 0 ? 1 : 0); i < width; i++) out.append('0');
        out.append(digits);
    }

    static B1Object makeDiffInterval(B1RequestContext ctx, B1CoreHost host, DateTimeCore.Value from,
                                     DateTimeCore.Value to, boolean absolute) {
        long[] parts = DateTimeCore.diff(host, from, to);
        B1DateState.IntervalObj iv = new B1DateState.IntervalObj();
        iv.rel.y = parts[0];
        iv.rel.m = parts[1];
        iv.rel.d = parts[2];
        iv.rel.h = parts[3];
        iv.rel.i = parts[4];
        iv.rel.s = parts[5];
        iv.rel.us = parts[6];
        iv.rel.invert = absolute ? 0 : (int) parts[7];
        iv.rel.days = parts[8];
        iv.hasDays = true;
        iv.initialized = true;
        return instantiateWithState(ctx, ctx.classDefinition("dateinterval"), iv);
    }

    // ------------------------------------------------------------------ serialization, __wakeup, __set_state

    static void deprecateWakeup(B1RequestContext ctx, String cls) {
        ctx.diagnostic("Deprecated", "Method " + cls
                + "::__wakeup() is deprecated since 8.5, this method is obsolete, as serialization hooks are provided by __unserialize() and __serialize()");
    }

    static void appendUserPropertiesToSerialize(B1RequestContext ctx, B1Object self, B1Array out) {
        Object[] raw = self.rawPropertyTable();
        for (int i = 0; i < raw.length; i += 2) {
            String key = (String) raw[i];
            Object val = raw[i + 1];
            if (val instanceof B1Ref r) val = r.get();
            out.put(ctx, B1Bytes.of(key.getBytes(StandardCharsets.ISO_8859_1)), val);
        }
    }

    static void restoreExtraProperties(B1RequestContext ctx, B1Object self, B1Array data, Set<String> reserved,
                                       boolean setState) {
        B1CoreHost host = ctx.builtins().host;
        for (int i = 0; i < data.size(); i++) {
            Object rawKey = data.keyAt(i);
            String keyIso = rawKey instanceof Long n ? Long.toString(n)
                    : new String(B1Bytes.bytes(rawKey), StandardCharsets.ISO_8859_1);
            if (reserved.contains(keyIso)) continue;
            String targetKey = keyIso;
            if (setState) {
                String declared = host.declaredKey(self.definition(), keyIso);
                if (declared != null) targetKey = declared;
            }
            Object rawVal = data.rawAt(i);
            if (rawVal instanceof B1Ref r && !(r.reference() && r.shared())) rawVal = r.get();
            Object displaced = self.serialReplace(ctx, targetKey, rawVal);
            if (displaced != pl.codeloom.php.core.PhpHost.MISSING) B1Object.release(ctx, displaced);
        }
    }

    private static B1Array serializeDateTime(B1RequestContext ctx, B1Object self) {
        B1DateState.DateObj dt = dateState(ctx, self);
        B1CoreHost host = ctx.builtins().host;
        B1Array out = new B1Array(4);
        out.put(ctx, B1Bytes.ofUtf8("date"), B1Bytes.wrap(DateTimeCore.formatBytes(host, SERIALIZE_DATE_FORMAT, dt.value)));
        out.put(ctx, B1Bytes.ofUtf8("timezone_type"), DateTimeCore.zoneType(host, dt.value.zone()));
        out.put(ctx, B1Bytes.ofUtf8("timezone"), B1Bytes.ofUtf8(DateTimeCore.displayName(dt.value.zone())));
        appendUserPropertiesToSerialize(ctx, self, out);
        return out;
    }

    private static void unserializeDateTime(B1RequestContext ctx, B1DateMethod m, B1Object self, Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "data", "array", arg);
        }
        applyDateTimeArray(ctx, self, data, m.immutable, true);
    }

    private static void wakeupDateTime(B1RequestContext ctx, B1Object self, boolean immutable) {
        B1Array props = self.rawDynamicAndDeclaredArray(ctx);
        try {
            applyDateTimeArray(ctx, self, props, immutable, false);
        } finally {
            B1Object.release(ctx, props);
        }
    }

    private static Object setStateDateTime(B1RequestContext ctx, B1DateMethod m, B1RequestContext.ClassDef called,
                                           Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "array", "array", arg);
        }
        B1DateState.DateObj dt = new B1DateState.DateObj(m.immutable);
        B1RequestContext.ClassDef target = ctx.classDefinition(m.immutable ? "datetimeimmutable" : "datetime");
        B1Object obj = instantiateWithState(ctx, target, dt);
        try {
            applyDateTimeArray(ctx, obj, data, m.immutable, false);
            return obj;
        } catch (Throwable ex) {
            throw B1Module.abandon(ctx, obj, ex);
        }
    }

    private static void applyDateTimeArray(B1RequestContext ctx, B1Object self, B1Array data, boolean immutable,
                                           boolean restoreExtra) {
        String base = immutable ? "DateTimeImmutable" : "DateTime";
        if (!(B1DateState.of(self) instanceof B1DateState.DateObj dt) || data == null) {
            throw ctx.error("Error", "Invalid serialization data for " + base + " object");
        }
        Object dObj = derefOrMissing(data, "date");
        Object tObj = derefOrMissing(data, "timezone_type");
        Object zObj = derefOrMissing(data, "timezone");
        if (!(dObj instanceof B1Bytes || dObj instanceof String) || !(tObj instanceof Long tzType)
                || !(zObj instanceof B1Bytes || zObj instanceof String)) {
            throw ctx.error("Error", "Invalid serialization data for " + base + " object");
        }
        DateTimeCore.Value val = DateTimeCore.unserializeDate(ctx.builtins().host, B1Bytes.bytes(dObj), tzType,
                B1Bytes.bytes(zObj));
        if (val == null) {
            throw ctx.error("Error", "Invalid serialization data for " + base + " object");
        }
        dt.value = val;
        dt.initialized = true;
        if (restoreExtra) {
            restoreExtraProperties(ctx, self, data, Set.of("date", "timezone_type", "timezone"), false);
        }
    }

    private static B1Array serializeZone(B1RequestContext ctx, B1Object self) {
        B1DateState.ZoneObj tz = zoneState(ctx, self);
        B1CoreHost host = ctx.builtins().host;
        B1Array out = new B1Array(3);
        out.put(ctx, B1Bytes.ofUtf8("timezone_type"), DateTimeCore.zoneType(host, tz.zone));
        out.put(ctx, B1Bytes.ofUtf8("timezone"), B1Bytes.ofUtf8(DateTimeCore.displayName(tz.zone)));
        appendUserPropertiesToSerialize(ctx, self, out);
        return out;
    }

    private static void unserializeZone(B1RequestContext ctx, B1DateMethod m, B1Object self, Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "data", "array", arg);
        }
        applyZoneArray(ctx, self, data, true);
    }

    private static void wakeupZone(B1RequestContext ctx, B1Object self) {
        B1Array props = self.rawDynamicAndDeclaredArray(ctx);
        try {
            applyZoneArray(ctx, self, props, false);
        } finally {
            B1Object.release(ctx, props);
        }
    }

    private static Object setStateZone(B1RequestContext ctx, B1DateMethod m, B1RequestContext.ClassDef called,
                                       Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "array", "array", arg);
        }
        B1DateState.ZoneObj tz = new B1DateState.ZoneObj();
        B1Object obj = instantiateWithState(ctx, ctx.classDefinition("datetimezone"), tz);
        try {
            applyZoneArray(ctx, obj, data, false);
            return obj;
        } catch (Throwable ex) {
            throw B1Module.abandon(ctx, obj, ex);
        }
    }

    private static void applyZoneArray(B1RequestContext ctx, B1Object self, B1Array data, boolean restoreExtra) {
        if (!(B1DateState.of(self) instanceof B1DateState.ZoneObj tz) || data == null) {
            throw ctx.error("Error", "Invalid serialization data for DateTimeZone object");
        }
        Object tObj = derefOrMissing(data, "timezone_type");
        Object zObj = derefOrMissing(data, "timezone");
        if (!(tObj instanceof Long tzType) || !(zObj instanceof B1Bytes || zObj instanceof String)) {
            throw ctx.error("Error", "Invalid serialization data for DateTimeZone object");
        }
        String zone = DateTimeCore.unserializeZone(ctx.builtins().host, tzType, B1Bytes.bytes(zObj));
        if (zone == null) {
            throw ctx.error("Error", "Invalid serialization data for DateTimeZone object");
        }
        tz.zone = zone;
        tz.initialized = true;
        if (restoreExtra) {
            restoreExtraProperties(ctx, self, data, Set.of("timezone_type", "timezone"), false);
        }
    }

    private static B1Array serializeInterval(B1RequestContext ctx, B1Object self) {
        B1DateState.IntervalObj iv = intervalState(ctx, self);
        B1Array out = new B1Array(12);
        if (iv.fromString) {
            out.put(ctx, B1Bytes.ofUtf8("from_string"), Boolean.TRUE);
            out.put(ctx, B1Bytes.ofUtf8("date_string"), iv.dateString != null ? iv.dateString : B1Bytes.ofUtf8(""));
        } else {
            out.put(ctx, B1Bytes.ofUtf8("y"), iv.rel.y);
            out.put(ctx, B1Bytes.ofUtf8("m"), iv.rel.m);
            out.put(ctx, B1Bytes.ofUtf8("d"), iv.rel.d);
            out.put(ctx, B1Bytes.ofUtf8("h"), iv.rel.h);
            out.put(ctx, B1Bytes.ofUtf8("i"), iv.rel.i);
            out.put(ctx, B1Bytes.ofUtf8("s"), iv.rel.s);
            out.put(ctx, B1Bytes.ofUtf8("f"), iv.rel.us / 1_000_000.0);
            out.put(ctx, B1Bytes.ofUtf8("invert"), (long) iv.rel.invert);
            out.put(ctx, B1Bytes.ofUtf8("days"), iv.hasDays ? iv.rel.days : Boolean.FALSE);
            out.put(ctx, B1Bytes.ofUtf8("from_string"), Boolean.FALSE);
        }
        appendUserPropertiesToSerialize(ctx, self, out);
        return out;
    }

    private static void unserializeInterval(B1RequestContext ctx, B1DateMethod m, B1Object self, Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "data", "array", arg);
        }
        applyIntervalArray(ctx, self, data, true);
    }

    private static void wakeupInterval(B1RequestContext ctx, B1Object self) {
        B1Array props = self.rawDynamicAndDeclaredArray(ctx);
        try {
            applyIntervalArray(ctx, self, props, false);
        } finally {
            B1Object.release(ctx, props);
        }
    }

    private static Object setStateInterval(B1RequestContext ctx, B1DateMethod m, B1RequestContext.ClassDef called,
                                           Object arg) {
        if (!(arg instanceof B1Array data)) {
            throw CoreArgs.typeError(ctx.builtins().host, m.display, 1, "array", "array", arg);
        }
        B1DateState.IntervalObj iv = new B1DateState.IntervalObj();
        B1Object obj = instantiateWithState(ctx, ctx.classDefinition("dateinterval"), iv);
        try {
            applyIntervalArray(ctx, obj, data, false);
            return obj;
        } catch (Throwable ex) {
            throw B1Module.abandon(ctx, obj, ex);
        }
    }

    private static void applyIntervalArray(B1RequestContext ctx, B1Object self, B1Array data, boolean restoreExtra) {
        if (!(B1DateState.of(self) instanceof B1DateState.IntervalObj iv) || data == null) {
            throw ctx.error("Error", "Invalid serialization data for DateInterval object");
        }
        Object fs = derefOrMissing(data, "from_string");
        Object ds = derefOrMissing(data, "date_string");
        if (Boolean.TRUE.equals(fs) && (ds instanceof B1Bytes || ds instanceof String)) {
            byte[] bytes = B1Bytes.bytes(ds);
            Object parsed = DateTimeCore.parseRelativeInterval(ctx.builtins().host, bytes, true);
            if (!(parsed instanceof Timelib.Rel rel)) {
                throw ctx.error("Error", (String) parsed);
            }
            iv.rel.copyFrom(rel);
            iv.fromString = true;
            iv.dateString = B1Bytes.wrap(bytes.clone());
            iv.hasDays = false;
            iv.initialized = true;
            if (restoreExtra) {
                restoreExtraProperties(ctx, self, data, Set.of("from_string", "date_string"), false);
            }
            return;
        }
        iv.rel.clear();
        iv.rel.y = intervalElement(ctx, derefOrMissing(data, "y"), -1L);
        iv.rel.m = intervalElement(ctx, derefOrMissing(data, "m"), -1L);
        iv.rel.d = intervalElement(ctx, derefOrMissing(data, "d"), -1L);
        iv.rel.h = intervalElement(ctx, derefOrMissing(data, "h"), -1L);
        iv.rel.i = intervalElement(ctx, derefOrMissing(data, "i"), -1L);
        iv.rel.s = intervalElement(ctx, derefOrMissing(data, "s"), -1L);
        Object f = derefOrMissing(data, "f");
        iv.rel.us = f instanceof Number fv ? Math.round(fv.doubleValue() * 1_000_000.0) : 0L;
        iv.rel.invert = intervalElement(ctx, derefOrMissing(data, "invert"), 0L) != 0L ? 1 : 0;
        Object days = derefOrMissing(data, "days");
        if (Boolean.FALSE.equals(days)) {
            iv.hasDays = false;
        } else {
            long dv = intervalElement(ctx, days, -1L);
            if (dv == -99999L) {
                iv.hasDays = false;
            } else {
                iv.rel.days = dv;
                iv.hasDays = true;
            }
        }
        iv.fromString = false;
        iv.dateString = null;
        iv.initialized = true;
        if (restoreExtra) {
            restoreExtraProperties(ctx, self, data,
                    Set.of("y", "m", "d", "h", "i", "s", "f", "invert", "days", "from_string"), false);
        }
    }

    private static long intervalElement(B1RequestContext ctx, Object val, long fallback) {
        if (val == B1Array.MISSING || val instanceof B1Array || val instanceof B1Object || val instanceof B1Closure
                || val instanceof pl.codeloom.php.core.PhpResource) {
            return fallback;
        }
        return ctx.castLongPrimitive(val);
    }

    static Object derefOrMissing(B1Array data, String key) {
        Object v = data.getOrMissing(B1Bytes.ofUtf8(key));
        return v instanceof B1Ref r ? r.get() : v;
    }

    // ------------------------------------------------------------------ parameter helpers (shared with B1DateBuiltins)

    static String optionalTimezoneArg(B1RequestContext ctx, String fn, Object val, int pos, String param) {
        if (val == B1Callable.OMITTED || val == null) return null;
        if (val instanceof B1Object obj && B1DateState.of(obj) instanceof B1DateState.ZoneObj tz) {
            tz.checkInitialized(ctx, obj);
            return tz.zone;
        }
        throw CoreArgs.typeError(ctx.builtins().host, fn, pos, param, "?DateTimeZone", val);
    }

    static String requiredTimezoneArg(B1RequestContext ctx, String fn, Object val, int pos, String param) {
        if (val instanceof B1Object obj && B1DateState.of(obj) instanceof B1DateState.ZoneObj tz) {
            tz.checkInitialized(ctx, obj);
            return tz.zone;
        }
        throw CoreArgs.typeError(ctx.builtins().host, fn, pos, param, "DateTimeZone", val);
    }

    static B1DateState.ZoneObj requiredTimezoneObj(B1RequestContext ctx, String fn, Object val, int pos, String param) {
        if (val instanceof B1Object obj && B1DateState.of(obj) instanceof B1DateState.ZoneObj tz) {
            tz.checkInitialized(ctx, obj);
            return tz;
        }
        throw CoreArgs.typeError(ctx.builtins().host, fn, pos, param, "DateTimeZone", val);
    }

    static B1DateState.DateObj requiredDateInterfaceArg(B1RequestContext ctx, String fn, Object val, int pos,
                                                        String param) {
        if (val instanceof B1Object obj && B1DateState.of(obj) instanceof B1DateState.DateObj dt) {
            dt.checkInitialized(ctx, obj);
            return dt;
        }
        throw CoreArgs.typeError(ctx.builtins().host, fn, pos, param, "DateTimeInterface", val);
    }

    static B1DateState.DateObj requiredSpecificDateArg(B1RequestContext ctx, String fn, Object val, int pos,
                                                       String param, boolean immutable) {
        if (val instanceof B1Object obj && B1DateState.of(obj) instanceof B1DateState.DateObj dt
                && dt.immutable == immutable) {
            dt.checkInitialized(ctx, obj);
            return dt;
        }
        throw CoreArgs.typeError(ctx.builtins().host, fn, pos, param,
                immutable ? "DateTimeImmutable" : "DateTime", val);
    }

    static B1DateState.IntervalObj requiredIntervalArg(B1RequestContext ctx, String fn, Object val, int pos,
                                                       String param) {
        if (val instanceof B1Object obj && B1DateState.of(obj) instanceof B1DateState.IntervalObj iv) {
            iv.checkInitialized(ctx, obj);
            return iv;
        }
        throw CoreArgs.typeError(ctx.builtins().host, fn, pos, param, "DateInterval", val);
    }

    static void checkNoNullBytes(B1RequestContext ctx, String fn, byte[] bytes, int pos, String param) {
        for (byte b : bytes) {
            if (b == 0) {
                throw CoreArgs.valueError(ctx.builtins().host, fn, pos, param, "must not contain any null bytes");
            }
        }
    }

    static byte[] stripTrailingAfterNul(byte[] bytes) {
        if (bytes == null) return null;
        for (int i = 0; i < bytes.length; i++) {
            if (bytes[i] == 0) {
                return java.util.Arrays.copyOf(bytes, i);
            }
        }
        return bytes;
    }

}
