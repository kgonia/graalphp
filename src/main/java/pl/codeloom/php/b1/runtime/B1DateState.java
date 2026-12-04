package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.DateCore;
import pl.codeloom.php.core.DateTimeCore;
import pl.codeloom.php.core.HeldValues;
import pl.codeloom.php.core.Timelib;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Internal C-struct state of ext/date's OOP classes on B1 ({@link B1InternalObject#internal()}), separate from PHP's
 * declared/dynamic property slots so user subclasses (e.g. Carbon extending DateTime or DateTimeImmutable) inherit
 * date-aware comparison, cloning, serialization and virtual properties alongside their own properties.
 */
abstract sealed class B1DateState permits B1DateState.DateObj, B1DateState.ZoneObj, B1DateState.IntervalObj,
        B1DateState.PeriodObj, B1DateState.PeriodIterObj {

    static final Object UNHANDLED = new Object();

    boolean initialized;
    String readonlySource;

    abstract B1DateState copyState(B1RequestContext ctx);

    abstract String baseClassName();

    final void checkInitialized(B1RequestContext ctx, B1Object self) {
        if (!initialized) {
            String cls = self.definition().name();
            String base = baseClassName();
            String msg = cls.equals(base)
                    ? "Object of type " + base + " has not been correctly initialized by calling parent::__construct() in its constructor"
                    : "Object of type " + cls + " (inheriting " + base + ") has not been correctly initialized by calling parent::__construct() in its constructor";
            throw ctx.error("DateObjectError", msg);
        }
    }

    /** Whether a virtual property of this name exists on the object (isset / property_exists / readSlow). */
    boolean hasVirtualProperty(String name) {
        return false;
    }

    /** isset() / !empty() on a virtual property without allocating temporary objects. */
    boolean issetVirtual(B1Object self, String name, boolean empty) {
        return false;
    }

    /** Reads a virtual property (borrowed or uncounted scalar), or UNHANDLED to fall through to slots/dynamic. */
    Object readVirtual(B1RequestContext ctx, B1Object self, String name, boolean quiet) {
        return UNHANDLED;
    }

    /** Write/reference place for a virtual property (direct: ++/-- and op= on the property itself). */
    B1Ref virtualPlace(B1RequestContext ctx, B1Object self, String name, boolean direct) {
        return null;
    }

    /** Place for foreach ($obj as $k => &$v) over virtual properties. */
    B1Ref foreachVirtualPlace(B1RequestContext ctx, B1Object self, String name) {
        return virtualPlace(ctx, self, name, false);
    }

    /** Writes a virtual property, returning true if handled, or false to fall through to slots/dynamic. */
    boolean writeVirtual(B1RequestContext ctx, B1Object self, String name, Object value) {
        return false;
    }

    /** Unsets a virtual property, returning true if handled. */
    boolean unsetVirtual(B1RequestContext ctx, B1Object self, String name) {
        return false;
    }

    /** Whether virtual properties appear in get_object_vars() / foreach over object properties. */
    boolean exposesInObjectVars() {
        return false;
    }

    /** Appends virtual (key, value) pairs (String key, PHP value) for var_dump, print_r, var_export and (array). */
    void appendVirtualEntries(B1RequestContext ctx, List<Object> pairs) {
    }

    // ------------------------------------------------------------------ concrete states

    /** DateTime (mutable) and DateTimeImmutable (immutable). */
    static final class DateObj extends B1DateState {
        final boolean immutable;
        DateTimeCore.Value value;

        DateObj(boolean immutable) {
            this.immutable = immutable;
        }

        DateObj(boolean immutable, DateTimeCore.Value value) {
            this.immutable = immutable;
            this.value = value;
            this.initialized = value != null;
        }

        @Override String baseClassName() {
            return immutable ? "DateTimeImmutable" : "DateTime";
        }

        @Override B1DateState copyState(B1RequestContext ctx) {
            return new DateObj(immutable, value);
        }

        @Override void appendVirtualEntries(B1RequestContext ctx, List<Object> pairs) {
            if (!initialized) return;
            B1CoreHost host = ctx.builtins().host;
            String date = DateTimeCore.format(host, "Y-m-d H:i:s.u".getBytes(StandardCharsets.US_ASCII), value);
            long tzType = DateTimeCore.zoneType(host, value.zone());
            String tz = DateTimeCore.displayName(value.zone());
            pairs.add("date");
            pairs.add(B1Bytes.ofUtf8(date));
            pairs.add("timezone_type");
            pairs.add(tzType);
            pairs.add("timezone");
            pairs.add(B1Bytes.ofUtf8(tz));
        }
    }

    /** DateTimeZone. */
    static final class ZoneObj extends B1DateState {
        String zone;

        ZoneObj() {
        }

        ZoneObj(String zone) {
            this.zone = zone;
            this.initialized = zone != null;
        }

        @Override String baseClassName() {
            return "DateTimeZone";
        }

        @Override B1DateState copyState(B1RequestContext ctx) {
            return new ZoneObj(zone);
        }

        @Override void appendVirtualEntries(B1RequestContext ctx, List<Object> pairs) {
            if (!initialized) return;
            B1CoreHost host = ctx.builtins().host;
            pairs.add("timezone_type");
            pairs.add(DateTimeCore.zoneType(host, zone));
            pairs.add("timezone");
            pairs.add(B1Bytes.ofUtf8(DateTimeCore.displayName(zone)));
        }
    }

    /** DateInterval. */
    static final class IntervalObj extends B1DateState {
        final Timelib.Rel rel = new Timelib.Rel();
        boolean hasDays;
        boolean fromString;
        B1Bytes dateString;

        IntervalObj() {
        }

        @Override String baseClassName() {
            return "DateInterval";
        }

        @Override B1DateState copyState(B1RequestContext ctx) {
            IntervalObj copy = new IntervalObj();
            copy.initialized = initialized;
            copy.rel.copyFrom(rel);
            copy.hasDays = hasDays;
            copy.fromString = fromString;
            copy.dateString = dateString;
            return copy;
        }

        private static boolean isIntervalProp(String name) {
            return switch (name) {
                case "y", "m", "d", "h", "i", "s", "f", "invert", "days" -> true;
                default -> false;
            };
        }

        @Override boolean hasVirtualProperty(String name) {
            return initialized && isIntervalProp(name);
        }

        @Override boolean issetVirtual(B1Object self, String name, boolean empty) {
            if (!initialized || !isIntervalProp(name)) return false;
            Object v = readVirtual(null, self, name, true);
            return empty ? B1RequestContext.truth(v) : v != null;
        }

        @Override B1Ref virtualPlace(B1RequestContext ctx, B1Object self, String name, boolean direct) {
            if (direct || !initialized || !isIntervalProp(name)) return null;
            B1Ref temp = new B1Ref();
            temp.adopt(B1Object.retain(readVirtual(ctx, self, name, false)));
            return ctx.keep(temp);
        }

        @Override B1Ref foreachVirtualPlace(B1RequestContext ctx, B1Object self, String name) {
            if (!initialized) return null;
            if (isIntervalProp(name)) return virtualPlace(ctx, self, name, false);
            if ("from_string".equals(name)) {
                B1Ref temp = new B1Ref();
                temp.adopt(Boolean.valueOf(fromString));
                return ctx.keep(temp);
            }
            if (fromString && "date_string".equals(name)) {
                B1Ref temp = new B1Ref();
                temp.adopt(dateString != null ? dateString : B1Bytes.ofUtf8(""));
                return ctx.keep(temp);
            }
            return null;
        }

        @Override Object readVirtual(B1RequestContext ctx, B1Object self, String name, boolean quiet) {
            if (!initialized) return UNHANDLED;
            return switch (name) {
                case "y" -> rel.y;
                case "m" -> rel.m;
                case "d" -> rel.d;
                case "h" -> rel.h;
                case "i" -> rel.i;
                case "s" -> rel.s;
                case "f" -> rel.us / 1_000_000.0;
                case "invert" -> (long) rel.invert;
                case "days" -> hasDays ? rel.days : Boolean.FALSE;
                default -> UNHANDLED;
            };
        }

        @Override boolean writeVirtual(B1RequestContext ctx, B1Object self, String name, Object value) {
            if (!initialized || !isIntervalProp(name) || "days".equals(name)) return false;
            if ("f".equals(name)) {
                double d = ctx.builtins().host.toDouble(value);
                rel.us = Math.round(d * 1_000_000.0);
                return true;
            }
            long n = ctx.castLongPrimitive(value);
            switch (name) {
                case "y" -> rel.y = n;
                case "m" -> rel.m = n;
                case "d" -> rel.d = n;
                case "h" -> rel.h = n;
                case "i" -> rel.i = n;
                case "s" -> rel.s = n;
                case "invert" -> rel.invert = n != 0 ? 1 : 0;
                default -> { return false; }
            }
            return true;
        }

        @Override boolean unsetVirtual(B1RequestContext ctx, B1Object self, String name) {
            return initialized && isIntervalProp(name);
        }

        @Override boolean exposesInObjectVars() {
            return initialized;
        }

        @Override void appendVirtualEntries(B1RequestContext ctx, List<Object> pairs) {
            if (!initialized) return;
            if (fromString) {
                pairs.add("from_string");
                pairs.add(Boolean.TRUE);
                pairs.add("date_string");
                pairs.add(dateString != null ? dateString : B1Bytes.ofUtf8(""));
                return;
            }
            pairs.add("y");
            pairs.add(rel.y);
            pairs.add("m");
            pairs.add(rel.m);
            pairs.add("d");
            pairs.add(rel.d);
            pairs.add("h");
            pairs.add(rel.h);
            pairs.add("i");
            pairs.add(rel.i);
            pairs.add("s");
            pairs.add(rel.s);
            pairs.add("f");
            pairs.add(rel.us / 1_000_000.0);
            pairs.add("invert");
            pairs.add((long) rel.invert);
            pairs.add("days");
            pairs.add(hasDays ? rel.days : Boolean.FALSE);
            pairs.add("from_string");
            pairs.add(Boolean.FALSE);
        }
    }

    /** DatePeriod: stores pure date/interval state (php_period_obj) and synthesizes fresh objects on property reads. */
    static final class PeriodObj extends B1DateState implements AutoCloseable, HeldValues {
        private final B1RequestContext ctx;
        B1RequestContext.ClassDef startClass;
        boolean startImmutable;
        DateTimeCore.Value start;
        DateTimeCore.Value current;
        DateTimeCore.Value end;
        final Timelib.Rel intervalRel = new Timelib.Rel();
        boolean intervalHasDays;
        boolean intervalFromString;
        B1Bytes intervalDateString;
        long recurrences;
        boolean includeStartDate;
        boolean includeEndDate;
        private B1Object[] lastSnapshot;

        PeriodObj(B1RequestContext ctx) {
            this.ctx = ctx;
        }

        @Override String baseClassName() {
            return "DatePeriod";
        }

        void copyIntervalFrom(IntervalObj src) {
            intervalRel.copyFrom(src.rel);
            intervalHasDays = src.hasDays;
            intervalFromString = src.fromString;
            intervalDateString = src.dateString;
        }

        B1Object makeStart(B1RequestContext ctx) {
            return start == null ? null : B1DateClasses.instantiateDate(ctx, startClass, startImmutable, start);
        }

        B1Object makeCurrent(B1RequestContext ctx) {
            return current == null ? null : B1DateClasses.instantiateDate(ctx, startClass, startImmutable, current);
        }

        B1Object makeEnd(B1RequestContext ctx) {
            return end == null ? null : B1DateClasses.instantiateDate(ctx, startClass, startImmutable, end);
        }

        B1Object makeInterval(B1RequestContext ctx) {
            if (!initialized) return null;
            IntervalObj iv = new IntervalObj();
            iv.rel.copyFrom(intervalRel);
            iv.hasDays = intervalHasDays;
            iv.fromString = intervalFromString;
            iv.dateString = intervalDateString;
            iv.initialized = true;
            return B1DateClasses.instantiateWithState(ctx, ctx.classDefinition("dateinterval"), iv);
        }

        private static Object readonlyCopy(B1RequestContext ctx, String propName, B1Object fresh) {
            if (fresh == null) return null;
            B1DateState ds = of(fresh);
            String src = "DatePeriod::$" + propName;
            ds.readonlySource = src;
            fresh.guardReadonlySlots(src);
            return ctx.keep(fresh);
        }

        @Override B1DateState copyState(B1RequestContext ctx) {
            PeriodObj copy = new PeriodObj(ctx);
            copy.initialized = initialized;
            copy.startClass = startClass;
            copy.startImmutable = startImmutable;
            copy.start = start;
            copy.current = current;
            copy.end = end;
            copy.intervalRel.copyFrom(intervalRel);
            copy.intervalHasDays = intervalHasDays;
            copy.intervalFromString = intervalFromString;
            copy.intervalDateString = intervalDateString;
            copy.recurrences = recurrences;
            copy.includeStartDate = includeStartDate;
            copy.includeEndDate = includeEndDate;
            return copy;
        }

        private static boolean isPeriodProp(String name) {
            return switch (name) {
                case "start", "current", "end", "interval", "recurrences", "include_start_date", "include_end_date" -> true;
                default -> false;
            };
        }

        @Override boolean hasVirtualProperty(String name) {
            return isPeriodProp(name);
        }

        @Override boolean issetVirtual(B1Object self, String name, boolean empty) {
            if (!initialized || !isPeriodProp(name)) return false;
            return switch (name) {
                case "start" -> start != null;
                case "current" -> current != null;
                case "end" -> end != null;
                case "interval" -> true;
                case "recurrences" -> !empty || recurrences != 0;
                case "include_start_date" -> !empty || includeStartDate;
                case "include_end_date" -> !empty || includeEndDate;
                default -> false;
            };
        }

        @Override Object readVirtual(B1RequestContext ctx, B1Object self, String name, boolean quiet) {
            if (!isPeriodProp(name)) return UNHANDLED;
            return switch (name) {
                case "start" -> readonlyCopy(ctx, "start", makeStart(ctx));
                case "current" -> readonlyCopy(ctx, "current", makeCurrent(ctx));
                case "end" -> readonlyCopy(ctx, "end", makeEnd(ctx));
                case "interval" -> readonlyCopy(ctx, "interval", makeInterval(ctx));
                case "recurrences" -> recurrences;
                case "include_start_date" -> includeStartDate;
                case "include_end_date" -> includeEndDate;
                default -> UNHANDLED;
            };
        }

        @Override B1Ref virtualPlace(B1RequestContext ctx, B1Object self, String name, boolean direct) {
            if (!isPeriodProp(name)) return null;
            throw ctx.error("Error", "Cannot modify readonly property DatePeriod::$" + name);
        }

        @Override boolean writeVirtual(B1RequestContext ctx, B1Object self, String name, Object value) {
            if (!isPeriodProp(name)) return false;
            throw ctx.error("Error", "Cannot modify readonly property DatePeriod::$" + name);
        }

        @Override boolean unsetVirtual(B1RequestContext ctx, B1Object self, String name) {
            if (!isPeriodProp(name)) return false;
            throw ctx.error("Error", "Cannot unset " + self.definition().name() + "::$" + name);
        }

        @Override boolean exposesInObjectVars() {
            return initialized;
        }

        @Override void appendVirtualEntries(B1RequestContext ctx, List<Object> pairs) {
            if (!initialized) return;
            B1Object s = makeStart(ctx);
            B1Object c = null;
            B1Object e = null;
            B1Object iv = null;
            try {
                c = makeCurrent(ctx);
                e = makeEnd(ctx);
                iv = makeInterval(ctx);
            } catch (Throwable ex) {
                Throwable pending = ex;
                pending = B1Thrown.released(ctx, s, pending);
                pending = B1Thrown.released(ctx, c, pending);
                pending = B1Thrown.released(ctx, e, pending);
                pending = B1Thrown.released(ctx, iv, pending);
                B1Thrown.propagate(pending);
            }
            B1Object[] prev = lastSnapshot;
            lastSnapshot = new B1Object[] {s, c, e, iv};
            releaseSnapshot(prev);
            pairs.add("start");
            pairs.add(s);
            pairs.add("current");
            pairs.add(c);
            pairs.add("end");
            pairs.add(e);
            pairs.add("interval");
            pairs.add(iv);
            pairs.add("recurrences");
            pairs.add(recurrences);
            pairs.add("include_start_date");
            pairs.add(includeStartDate);
            pairs.add("include_end_date");
            pairs.add(includeEndDate);
        }

        private void releaseSnapshot(B1Object[] snap) {
            if (snap == null) return;
            Throwable pending = null;
            for (B1Object obj : snap) {
                pending = B1Thrown.released(ctx, obj, pending);
            }
            B1Thrown.propagate(pending);
        }

        @Override public void close() {
            B1Object[] snap = lastSnapshot;
            lastSnapshot = null;
            releaseSnapshot(snap);
        }

        @Override public void heldValues(Consumer<Object> visit) {
            B1Object[] snap = lastSnapshot;
            if (snap == null) return;
            for (B1Object obj : snap) {
                if (obj != null) visit.accept(obj);
            }
        }
    }

    /** InternalIterator backing DatePeriod::getIterator(). */
    static final class PeriodIterObj extends B1DateState implements AutoCloseable, HeldValues {
        private final B1RequestContext ctx;
        B1InternalObject periodObject;
        B1Object currentYielded;
        long index;
        boolean valid;

        PeriodIterObj(B1RequestContext ctx, B1InternalObject periodObject) {
            this.ctx = ctx;
            this.periodObject = (B1InternalObject) B1Object.retain(periodObject);
            this.initialized = true;
        }

        void setCurrentYielded(B1Object next) {
            B1Object old = currentYielded;
            currentYielded = (B1Object) B1Object.retain(next);
            B1Object.release(ctx, old);
        }

        @Override String baseClassName() {
            return "InternalIterator";
        }

        @Override B1DateState copyState(B1RequestContext ctx) {
            throw ctx.error("Error", "Trying to clone an uncloneable object of class InternalIterator");
        }

        @Override public void close() {
            B1Object p = periodObject;
            B1Object cy = currentYielded;
            periodObject = null;
            currentYielded = null;
            Throwable pending = null;
            pending = B1Thrown.released(ctx, p, pending);
            pending = B1Thrown.released(ctx, cy, pending);
            B1Thrown.propagate(pending);
        }

        @Override public void heldValues(Consumer<Object> visit) {
            if (periodObject != null) visit.accept(periodObject);
            if (currentYielded != null) visit.accept(currentYielded);
        }
    }

    // ------------------------------------------------------------------ comparison & property helpers

    static B1DateState of(Object obj) {
        return obj instanceof B1InternalObject io && io.internal() instanceof B1DateState ds ? ds : null;
    }

    /** Whether compareObjects(a, b) is governed by ext/date's custom object comparison handlers. */
    static boolean handlesCompare(B1Object a, B1Object b) {
        B1DateState sa = of(a);
        B1DateState sb = of(b);
        return sa instanceof DateObj || sb instanceof DateObj
                || sa instanceof ZoneObj || sb instanceof ZoneObj
                || sa instanceof IntervalObj || sb instanceof IntervalObj;
    }

    static int compare(B1RequestContext ctx, B1Object a, B1Object b) {
        B1DateState sa = of(a);
        B1DateState sb = of(b);
        if (sa instanceof DateObj da && sb instanceof DateObj db) {
            if (!da.initialized || !db.initialized) {
                throw ctx.error("DateObjectError", "Trying to compare an incomplete DateTime or DateTimeImmutable object");
            }
            int cmp = Long.compare(da.value.sse(), db.value.sse());
            return cmp != 0 ? cmp : Long.compare(da.value.us(), db.value.us());
        }
        if (sa instanceof DateObj || sb instanceof DateObj) {
            return 1;
        }
        if (sa instanceof IntervalObj && sb instanceof IntervalObj) {
            ctx.diagnostic("Warning", "Cannot compare DateInterval objects");
            return 1;
        }
        if (sa instanceof IntervalObj || sb instanceof IntervalObj) {
            return 1;
        }
        if (sa instanceof ZoneObj za && sb instanceof ZoneObj zb) {
            if (!za.initialized || !zb.initialized) {
                throw ctx.error("DateObjectError", "Trying to compare uninitialized DateTimeZone objects");
            }
            B1CoreHost host = ctx.builtins().host;
            long ta = DateTimeCore.zoneType(host, za.zone);
            long tb = DateTimeCore.zoneType(host, zb.zone);
            if (ta != tb) {
                throw ctx.error("DateException", "Cannot compare two different kinds of DateTimeZone objects");
            }
            String na = DateTimeCore.displayName(za.zone);
            String nb = DateTimeCore.displayName(zb.zone);
            return na.equals(nb) ? 0 : 1;
        }
        return 1;
    }

    /** Builds the combined propertyTable (declared/dynamic + virtual entries) for a Date* object. */
    static Object[] withVirtualTable(B1RequestContext ctx, B1DateState state, Object[] baseTable) {
        List<Object> extra = new ArrayList<>(20);
        state.appendVirtualEntries(ctx, extra);
        if (extra.isEmpty()) return baseTable;
        Object[] merged = new Object[baseTable.length + extra.size()];
        System.arraycopy(baseTable, 0, merged, 0, baseTable.length);
        for (int i = 0; i < extra.size(); i++) {
            merged[baseTable.length + i] = extra.get(i);
        }
        return merged;
    }

    /** Appends virtual entries to get_object_vars() when exposesInObjectVars() is true. */
    static B1Array withObjectVars(B1RequestContext ctx, B1DateState state, B1Array baseVars) {
        if (!state.exposesInObjectVars()) return baseVars;
        List<Object> extra = new ArrayList<>(20);
        state.appendVirtualEntries(ctx, extra);
        if (extra.isEmpty()) return baseVars;
        B1Array out = baseVars.unique() && !baseVars.frozen() ? baseVars : baseVars.writable();
        if (out != baseVars) baseVars.release(ctx);
        for (int i = 0; i < extra.size(); i += 2) {
            String key = (String) extra.get(i);
            B1Bytes bKey = B1Bytes.ofUtf8(key);
            if (!out.contains(bKey)) {
                out.put(ctx, bKey, extra.get(i + 1));
            }
        }
        return out;
    }
}
