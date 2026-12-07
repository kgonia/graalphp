package pl.codeloom.php.core;

import pl.codeloom.php.ffi.NativeLibrary;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * preg_* on the system PCRE2 through FFM (D7), mirroring ext/pcre/php_pcre.c: the same delimiter and modifier
 * parsing, a per-regex cache of compiled and JIT-ed patterns, the same empty-match stepping and error codes. The
 * shared core's: one instance per request (Truffle's context, B1's request), whose values are the host's (subject
 * and pattern strings, the matches arrays, callbacks); Truffle's PcreFunctions and B1's B1PcreBuiltins parse the
 * arguments and call it. Its native memory is freed by {@link #close}.
 */
public final class PcreCore {
    private final PhpHost host;
    private final Patterns shared;
    private final Probe probe;

    /** The request's engine: values made by host, patterns shared through shared (per process or per request). */
    public PcreCore(PhpHost host, Patterns shared, Probe probe) {
        this.host = host;
        this.shared = shared;
        this.probe = probe;
    }

    /** Measurement hooks a host may install (Truffle's php.Debug PcreRecorder and NativeClock). */
    public interface Probe {
        /** Before a pcre2_match call. */
        void match(Object regex, byte[] pattern, int options, boolean jit, byte[] subject, long start, int matchOptions);

        /** Whether matches and compiles are timed (then {@link #matched} and {@link #compiled} are called). */
        boolean timed();

        void matched(long nanos, long clockCost);

        void compiled(long nanos);
    }

    // pcre2.h
    private static final int CASELESS = 0x00000008;
    private static final int DOLLAR_ENDONLY = 0x00000010;
    private static final int DOTALL = 0x00000020;
    private static final int DUPNAMES = 0x00000040;
    private static final int EXTENDED = 0x00000080;
    private static final int MULTILINE = 0x00000400;
    private static final int NO_AUTO_CAPTURE = 0x00002000;
    private static final int UCP = 0x00020000;
    private static final int UNGREEDY = 0x00040000;
    private static final int UTF = 0x00080000;
    private static final int ANCHORED = 0x80000000;
    private static final int NO_UTF_CHECK = 0x40000000;
    private static final int NOTEMPTY_ATSTART = 0x00000008;
    private static final int JIT_COMPLETE = 1;
    private static final int INFO_CAPTURECOUNT = 4;
    private static final int INFO_JITSIZE = 10;
    private static final int NEVER_BACKSLASH_C = 0x00100000;
    private static final int INFO_NAMECOUNT = 17;
    private static final int INFO_NAMEENTRYSIZE = 18;
    private static final int INFO_NAMETABLE = 19;
    private static final int ERROR_NOMATCH = -1;
    private static final int EXTRA_CASELESS_RESTRICT = 0x00000080;

    // PHP's preg_* flags and preg_last_error() codes
    private static final long PATTERN_ORDER = 1;
    private static final long SET_ORDER = 2;
    private static final long OFFSET_CAPTURE = 256;
    private static final long UNMATCHED_AS_NULL = 512;
    private static final long SPLIT_NO_EMPTY = 1;
    private static final long SPLIT_DELIM_CAPTURE = 2;
    private static final long SPLIT_OFFSET_CAPTURE = 4;
    private static final String[] ERROR_MESSAGES = {"No error", "Internal error",
            "Backtrack limit exhausted", "Recursion limit exhausted",
            "Malformed UTF-8 characters, possibly incorrectly encoded",
            "The offset did not correspond to the beginning of a valid UTF-8 code point", "JIT stack limit exhausted"};

    /**
     * Compiled patterns shared by every context of the engine, by regex string (php-src's per-process pcre
     * cache, with its 4096-entry bound): a compiled pattern and its JIT code are read-only while matching, so
     * threads share them. Past the bound a pattern is compiled for the context alone and freed with it.
     */
    public static final class Patterns implements AutoCloseable {
        private static final int LIMIT = 4096;
        private final java.util.concurrent.ConcurrentHashMap<Object, Compiled> compiled =
                new java.util.concurrent.ConcurrentHashMap<>();

        /**
         * Frees the compiled patterns, for an owner that outlives every engine sharing them (B1's request, whose
         * engine is closed first); Truffle's language-wide cache lives as long as the process.
         */
        @Override
        public void close() {
            for (Compiled pattern : compiled.values()) {
                Native.free(Native.CODE_FREE, pattern.code());
            }
            compiled.clear();
        }
    }

    /** A pattern as compiled: the code, its group names, and how it was compiled. */
    private record Compiled(MemorySegment code, boolean jit, boolean utf, int groups, byte[][] names,
                            byte[] pattern, int options, boolean shared, boolean verbs) {
    }

    private static final int FAST_REGEX_SIZE = 16;
    private static final int FAST_REGEX_MASK = FAST_REGEX_SIZE - 1;
    /** This context's view of the compiled patterns, by regex string, with their match blocks. */
    private final Map<Object, Regex> regexes = new HashMap<>();
    /** Direct-mapped + 1-entry MRU front cache for repeated constant patterns (avoids HashMap.getNode). */
    private Object lastRegexKey;
    private Regex lastRegex;
    private final Object[] fastRegexKeys = new Object[FAST_REGEX_SIZE];
    private final Regex[] fastRegexValues = new Regex[FAST_REGEX_SIZE];
    /** This context's match context and JIT stack (PCRE2 needs one stack per thread matching), made on first use. */
    private MemorySegment matchContext;
    private MemorySegment jitStack;
    /** Parsed preg_replace replacement strings. */
    private final Map<Object, Template> templates = new HashMap<>();
    private Object lastTemplateKey;
    private Template lastTemplate;
    /** Reusable Matcher for non-nested calls (eliminates per-call Matcher allocation). */
    private Matcher reusableMatcher;
    private final SubjectCache subjects = new SubjectCache();
    private int lastError;

    /** A compiled pattern with its group names and a reusable match block (php-src's mdata, guarded the same way). */
    private static final class Regex {
        final Compiled compiled;
        final MemorySegment code;
        /** JIT-compiled: matches without a UTF check go through pcre2_jit_match, as php-src does. */
        final boolean jit;
        final boolean utf;
        final int groups;
        /** The groups' names as host strings (null for an unnamed group). */
        final Object[] names;
        /** Whether there are named groups and no two share a name. */
        final boolean namedDistinct;
        /** Whether the pattern may have backtracking verbs, so a match may have a mark. */
        final boolean verbs;
        final MemorySegment matchData;
        final MemorySegment ovector;
        boolean matchDataInUse;
        /** The pattern without delimiters and its compile options, for a probe (PcreRecorder). */
        byte[] pattern;
        int options;

        Regex(PhpHost host, Compiled compiled) {
            this.compiled = compiled;
            this.code = compiled.code();
            this.jit = compiled.jit();
            this.utf = compiled.utf();
            this.groups = compiled.groups();
            this.names = new Object[compiled.names().length];
            java.util.Set<String> seen = new java.util.HashSet<>();
            boolean distinct = true;
            for (int i = 0; i < names.length; i++) {
                byte[] name = compiled.names()[i];
                names[i] = name == null ? null : host.string(name);
                distinct &= name == null || seen.add(new String(name, StandardCharsets.ISO_8859_1));
            }
            this.namedDistinct = !seen.isEmpty() && distinct;
            this.verbs = compiled.verbs();
            this.pattern = compiled.pattern();
            this.options = compiled.options();
            this.matchData = Native.createMatchData(code);
            try {
                this.ovector = Native.ovector(matchData, groups);
            } catch (RuntimeException | Error e) {
                Native.free(Native.MATCH_DATA_FREE, matchData);
                throw e;
            }
        }
    }

    /**
     * Where subjects live in native memory, cached by the identity of their (never modified) byte arrays: the block
     * parser and the tag processor call preg_match on one document thousands of times at growing offsets, and it is
     * copied once. Entries own reusable native buffers, so a new subject costs a copy, not an allocation: a fresh
     * Arena.ofAuto segment per subject cost ~6 us for a 10 KB post (zeroing, cleaner, reference processing), thirty
     * times the match itself, and preg_replace chains produce a new subject per call. An entry in use by an outer
     * call (a preg_replace_callback callback calling preg_* again) is never reused. Small subjects (most calls)
     * skip the cache: they are copied into a free scratch buffer, slot -1 - index. Scratch buffers are leased and
     * released one by one, not as a stack: a fiber suspended in a preg_replace_callback callback keeps its buffer
     * while other code, or another fiber, matches and finishes.
     *
     * <p>Buffers come from libc malloc/free rather than shared or automatic arenas: a shared arena acquires and
     * releases its session around every downcall (taking a 13-byte match from 12 to 23 ns), while automatic arenas
     * defer freeing until Old Gen GC, retaining dead off-heap buffers across long-lived workers. Buffers are freed
     * immediately on growth, trimmed when oversized between requests, and freed deterministically on {@link #close}.
     */
    private static final class SubjectCache {
        private static final int LARGE = 4096;
        private static final int WARM_SCRATCH = 4;
        private static final long MAX_WARM_BUFFER = 64L * 1024;
        private static final int EMPTY_SLOT = Integer.MIN_VALUE;
        private MemorySegment emptySubject;
        private MemorySegment[] scratch = new MemorySegment[WARM_SCRATCH];
        private boolean[] scratchInUse = new boolean[WARM_SCRATCH];
        private byte[][] subjects = new byte[8][];
        private MemorySegment[] buffers = new MemorySegment[8];
        private int[] users = new int[8];
        /** Whether a match from offset 0 has found the entry's subject valid UTF-8 (php-src's IS_STR_VALID_UTF8). */
        private boolean[] valid = new boolean[8];
        private int next;

        /** The entry holding the subject's native copy (copied in unless already there); release it after use. */
        int acquire(byte[] subject) {
            if (subject.length == 0) {
                return EMPTY_SLOT;
            }
            if (subject.length < LARGE) {
                return acquireScratch(subject);
            }
            for (int i = 0; i < subjects.length; i++) {
                if (subjects[i] == subject) {
                    users[i]++;
                    return i;
                }
            }
            int slot = unusedSlot();
            MemorySegment existing = buffers[slot];
            if (existing == null || existing.byteSize() < subject.length) {
                long size = Math.max(256L, Integer.highestOneBit(Math.max(1, subject.length)) * 2L);
                MemorySegment fresh = Native.alloc(size);
                buffers[slot] = fresh;
                if (existing != null) {
                    Native.free(Native.FREE, existing);
                }
            }
            MemorySegment.copy(subject, 0, buffers[slot], ValueLayout.JAVA_BYTE, 0, subject.length);
            subjects[slot] = subject;
            users[slot] = 1;
            valid[slot] = false;
            return slot;
        }

        private int acquireScratch(byte[] subject) {
            int index = 0;
            while (index < scratch.length && scratchInUse[index]) {
                index++;
            }
            if (index == scratch.length) {
                scratch = Arrays.copyOf(scratch, index * 2);
                scratchInUse = Arrays.copyOf(scratchInUse, index * 2);
            }
            MemorySegment buffer = scratch[index];
            if (buffer == null || buffer.byteSize() < subject.length) {
                MemorySegment fresh = Native.alloc(LARGE);
                scratch[index] = fresh;
                if (buffer != null) {
                    Native.free(Native.FREE, buffer);
                }
                buffer = fresh;
            }
            MemorySegment.copy(subject, 0, buffer, ValueLayout.JAVA_BYTE, 0, subject.length);
            scratchInUse[index] = true;
            return -1 - index;
        }

        MemorySegment segment(int slot) {
            if (slot == EMPTY_SLOT) {
                MemorySegment empty = emptySubject;
                if (empty == null) {
                    empty = Native.alloc(1L);
                    emptySubject = empty;
                }
                return empty;
            }
            return slot >= 0 ? buffers[slot] : scratch[-1 - slot];
        }

        void release(int slot) {
            if (slot == EMPTY_SLOT) {
                return;
            }
            if (slot >= 0) {
                users[slot]--;
            } else {
                scratchInUse[-1 - slot] = false;
            }
        }

        /** Drops references to previous request's large byte[] subjects and frees oversized idle native buffers. */
        void clearIdleSubjects() {
            for (int i = 0; i < subjects.length; i++) {
                if (users[i] == 0) {
                    subjects[i] = null;
                    valid[i] = false;
                    MemorySegment seg = buffers[i];
                    if (seg != null && seg.byteSize() > MAX_WARM_BUFFER) {
                        buffers[i] = null;
                        Native.free(Native.FREE, seg);
                    }
                }
            }
            for (int i = WARM_SCRATCH; i < scratch.length; i++) {
                if (!scratchInUse[i] && scratch[i] != null) {
                    MemorySegment seg = scratch[i];
                    scratch[i] = null;
                    Native.free(Native.FREE, seg);
                }
            }
        }

        /** Frees every native subject and scratch buffer deterministically (idempotent). */
        void close() {
            for (int i = 0; i < buffers.length; i++) {
                MemorySegment seg = buffers[i];
                if (seg != null) {
                    buffers[i] = null;
                    Native.free(Native.FREE, seg);
                }
                subjects[i] = null;
                users[i] = 0;
                valid[i] = false;
            }
            for (int i = 0; i < scratch.length; i++) {
                MemorySegment seg = scratch[i];
                if (seg != null) {
                    scratch[i] = null;
                    Native.free(Native.FREE, seg);
                }
                scratchInUse[i] = false;
            }
            if (emptySubject != null) {
                MemorySegment seg = emptySubject;
                emptySubject = null;
                Native.free(Native.FREE, seg);
            }
            next = 0;
        }

        /** Total native bytes currently allocated across subject, scratch, and empty buffers. */
        long allocatedBytes() {
            long total = emptySubject == null ? 0L : emptySubject.byteSize();
            for (MemorySegment seg : buffers) {
                if (seg != null) {
                    total += seg.byteSize();
                }
            }
            for (MemorySegment seg : scratch) {
                if (seg != null) {
                    total += seg.byteSize();
                }
            }
            return total;
        }

        private int unusedSlot() {
            for (int k = 0; k < users.length; k++) {
                int i = (next + k) % users.length;
                if (users[i] == 0) {
                    next = (i + 1) % users.length;
                    return i;
                }
            }
            int slot = users.length;
            subjects = Arrays.copyOf(subjects, slot * 2);
            buffers = Arrays.copyOf(buffers, slot * 2);
            users = Arrays.copyOf(users, slot * 2);
            valid = Arrays.copyOf(valid, slot * 2);
            next = slot + 1;
            return slot;
        }
    }

    private Matcher acquireMatcher(Regex regex, byte[] subject) {
        Matcher m = reusableMatcher;
        if (m != null) {
            reusableMatcher = null;
        } else {
            m = new Matcher(this);
        }
        try {
            return m.init(regex, subject);
        } catch (RuntimeException | Error e) {
            if (reusableMatcher == null) {
                reusableMatcher = m;
            }
            throw e;
        }
    }

    /** One preg call's view of a subject (its native copy) and the current match block; reused across non-nested calls. */
    private static final class Matcher implements AutoCloseable {
        final PcreCore pcre;
        final SubjectCache subjects;
        final Probe probe;
        Regex regex;
        byte[] subject;
        MemorySegment nativeSubject;
        int subjectSlot;
        MemorySegment matchData;
        MemorySegment ovector;
        boolean ownsMatchData;
        MemorySegment matchContext;

        Matcher(PcreCore pcre) {
            this.pcre = pcre;
            this.probe = pcre.probe;
            this.subjects = pcre.subjects;
        }

        Matcher init(Regex regex, byte[] subject) {
            this.regex = regex;
            this.subject = subject;
            this.matchContext = pcre.matchContext();
            this.subjectSlot = subjects.acquire(subject);
            this.nativeSubject = subjects.segment(subjectSlot);
            if (regex.matchDataInUse) {
                // a nested call on the same pattern (from a callback) matches into a block of its own
                ownsMatchData = true;
                MemorySegment block = MemorySegment.NULL;
                try {
                    block = Native.createMatchData(regex.code);
                    ovector = Native.ovector(block, regex.groups);
                } catch (RuntimeException | Error e) {
                    Native.free(Native.MATCH_DATA_FREE, block);
                    subjects.release(subjectSlot);
                    this.regex = null;
                    this.subject = null;
                    this.nativeSubject = null;
                    this.matchContext = null;
                    throw e;
                }
                matchData = block;
            } else {
                ownsMatchData = false;
                regex.matchDataInUse = true;
                matchData = regex.matchData;
                ovector = regex.ovector;
            }
            return this;
        }

        int match(long start, int options) {
            int rc;
            if (probe == null) {
                rc = Native.match(regex.code, regex.jit, nativeSubject, subject.length, start, options, matchData,
                        matchContext);
            } else {
                probe.match(regex, regex.pattern, regex.options, regex.jit, subject, start, options);
                long t0 = probe.timed() ? System.nanoTime() : 0;
                rc = Native.match(regex.code, regex.jit, nativeSubject, subject.length, start, options, matchData,
                        matchContext);
                if (probe.timed()) {
                    long t1 = System.nanoTime();
                    probe.matched(t1 - t0, System.nanoTime() - t1);
                }
            }
            // PCRE2 checked the UTF-8 from offset 0 to the end and found no error: the whole subject is valid
            if (start == 0 && (options & NO_UTF_CHECK) == 0 && (rc >= 0 || rc == ERROR_NOMATCH) && subjectSlot >= 0) {
                subjects.valid[subjectSlot] = true;
            }
            return rc;
        }

        int start(int group) {
            return offset(2 * group);
        }

        int end(int group) {
            return offset(2 * group + 1);
        }

        private int offset(int index) {
            long value = ovector.getAtIndex(ValueLayout.JAVA_LONG, index);
            return value == -1 ? -1 : (int) value;
        }

        /**
         * The options for a call's first match: a /u pattern lets PCRE2 check the UTF-8, unless the subject is known
         * valid (cached large subject or pure ASCII short subject) and start isn't inside a character. Later matches
         * don't check.
         */
        int firstOptions(long start) {
            if (!regex.utf || subject.length == 0) {
                return NO_UTF_CHECK;
            }
            if (subjectSlot >= 0) {
                boolean known = subjects.valid[subjectSlot] && (start < subject.length
                        ? (subject[(int) start] & 0xC0) != 0x80 : start == subject.length);
                return known ? NO_UTF_CHECK : 0;
            }
            return Ascii.isAscii(subject) ? NO_UTF_CHECK : 0;
        }

        /** calc_unit_len: one byte, or one UTF-8 character in /u mode. */
        int unitLength(int position) {
            if (!regex.utf) {
                return 1;
            }
            int end = position + 1;
            while (end < subject.length && (subject[end] & 0xC0) == 0x80) {
                end++;
            }
            return end - position;
        }

        @Override
        public void close() {
            if (ownsMatchData) {
                Native.free(Native.MATCH_DATA_FREE, matchData);
            } else {
                regex.matchDataInUse = false;
            }
            subjects.release(subjectSlot);
            regex = null;
            subject = null;
            nativeSubject = null;
            matchData = null;
            ovector = null;
            matchContext = null;
            ownsMatchData = false;
            if (pcre.reusableMatcher == null) {
                pcre.reusableMatcher = this;
            }
        }
    }

    private MemorySegment matchContext() {
        MemorySegment context = matchContext;
        if (context == null) {
            MemorySegment stack = Native.jitStack();
            try {
                context = Native.matchContext(stack);
            } catch (RuntimeException | Error e) {
                Native.free(Native.JIT_STACK_FREE, stack);
                throw e;
            }
            jitStack = stack;
            matchContext = context;
        }
        return context;
    }

    /** Frees this request's native memory: match blocks, the match context, patterns not shared. */
    public void close() {
        lastRegexKey = null;
        lastRegex = null;
        Arrays.fill(fastRegexKeys, null);
        Arrays.fill(fastRegexValues, null);
        lastTemplateKey = null;
        lastTemplate = null;
        reusableMatcher = null;
        subjects.close();
        pool.clear();
        templates.clear();
        for (Regex regex : regexes.values()) {
            Native.free(Native.MATCH_DATA_FREE, regex.matchData);
            if (!regex.compiled.shared()) {
                Native.free(Native.CODE_FREE, regex.code);
            }
        }
        regexes.clear();
        if (matchContext != null) {
            Native.free(Native.MATCH_CONTEXT_FREE, matchContext);
            matchContext = null;
        }
        if (jitStack != null) {
            Native.free(Native.JIT_STACK_FREE, jitStack);
            jitStack = null;
        }
    }

    /** preg_last_error(). */
    public int lastError() {
        return lastError;
    }

    /** Sets preg_last_error(), for a request restored from another's state (CoreState.restore). */
    void restoreLastError(int error) {
        lastError = error;
        trimIdle();
    }

    /** Releases oversized idle native subject buffers and replacement sinks between requests. */
    public void trimIdle() {
        subjects.clearIdleSubjects();
        trimPool();
    }

    /** Total native bytes currently allocated for subject and scratch buffers. */
    public long nativeSubjectBytes() {
        return subjects.allocatedBytes();
    }

    /** preg_last_error_msg(). */
    public byte[] lastErrorMessage() {
        return ERROR_MESSAGES[lastError].getBytes(StandardCharsets.US_ASCII);
    }

    /** The parsed replacement string (cached; bounded, as one-off replacements would otherwise pile up). */
    private Template template(Object source) {
        if (source == lastTemplateKey) {
            return lastTemplate;
        }
        Template cached = templates.get(source);
        if (cached == null) {
            cached = Template.parse(host.bytes(source));
            if (templates.size() > 4096) {
                templates.clear();
            }
            templates.put(source, cached);
        }
        lastTemplateKey = source;
        lastTemplate = cached;
        return cached;
    }

    // ---- compiling ----

    /** A pattern php-src refuses to compile; the message is its warning's. */
    private static final class BadPattern extends RuntimeException {
        private static final long serialVersionUID = 1L;

        BadPattern(String message) {
            super(message, null, false, false);
        }
    }

    /**
     * pcre_get_compiled_regex_cache: the compiled pattern, or null (preg_last_error() PREG_INTERNAL_ERROR) for one
     * that doesn't compile, after the function's warning.
     */
    private Regex compile(Object regexString, String function) {
        return compile(regexString, function, null);
    }

    /** compile; for a pattern that doesn't compile, warning[0] gets the message of php-src's warning instead. */
    private Regex compile(Object regexString, String function, String[] warning) {
        if (regexString == lastRegexKey) {
            return lastRegex;
        }
        int slot = regexString.hashCode() & FAST_REGEX_MASK;
        Object fk = fastRegexKeys[slot];
        if (fk == regexString || (fk != null && fk.equals(regexString))) {
            Regex hit = fastRegexValues[slot];
            lastRegexKey = fk;
            lastRegex = hit;
            return hit;
        }
        Regex cached = regexes.get(regexString);
        if (cached != null) {
            fastRegexKeys[slot] = regexString;
            fastRegexValues[slot] = cached;
            lastRegexKey = regexString;
            lastRegex = cached;
            return cached;
        }
        Patterns patterns = shared;
        Compiled compiled = patterns.compiled.get(regexString);
        if (compiled == null) {
            try {
                compiled = compileNew(host.bytes(regexString), patterns.compiled.size() < Patterns.LIMIT, probe);
            } catch (BadPattern e) {
                lastError = 1;
                if (warning != null) {
                    warning[0] = e.getMessage();
                } else {
                    host.warning(function + "(): " + e.getMessage());
                }
                return null;
            }
            if (compiled.shared()) {
                Object sharedKey = regexString instanceof String ? regexString
                        : host.string(host.bytes(regexString).clone());
                Compiled raced = patterns.compiled.putIfAbsent(sharedKey, compiled);
                if (raced != null) {
                    Native.free(Native.CODE_FREE, compiled.code());
                    compiled = raced;
                }
            }
        }
        Regex regex;
        try {
            regex = new Regex(host, compiled);
        } catch (RuntimeException | Error e) {
            if (!compiled.shared()) {
                Native.free(Native.CODE_FREE, compiled.code());
            }
            throw e;
        }
        regexes.put(regexString, regex);
        fastRegexKeys[slot] = regexString;
        fastRegexValues[slot] = regex;
        lastRegexKey = regexString;
        lastRegex = regex;
        return regex;
    }

    private static Compiled compileNew(byte[] regex, boolean shared, Probe probe) {
        int p = 0;
        while (p < regex.length && isSpace(regex[p])) {
            p++;
        }
        if (p == regex.length) {
            throw new BadPattern("Empty regular expression");
        }
        byte startDelimiter = regex[p];
        if (Character.isLetterOrDigit(startDelimiter) || startDelimiter == '\\' || startDelimiter == 0) {
            throw new BadPattern("Delimiter must not be alphanumeric, backslash, or NUL byte");
        }
        int bracket = "([{<".indexOf(startDelimiter);
        byte endDelimiter = bracket >= 0 ? (byte) ")]}>".charAt(bracket) : startDelimiter;
        int patternStart = ++p;
        int depth = 1;
        while (p < regex.length) {
            if (regex[p] == '\\' && p + 1 < regex.length) {
                p++;
            } else if (regex[p] == endDelimiter && (bracket < 0 || --depth <= 0)) {
                break;
            } else if (bracket >= 0 && regex[p] == startDelimiter) {
                depth++;
            }
            p++;
        }
        if (p >= regex.length) {
            throw new BadPattern("No ending " + (bracket < 0 ? "" : "matching ") + "delimiter '" + (char) endDelimiter
                    + "' found");
        }
        int patternEnd = p++;
        int options = 0;
        int extra = 0;
        for (; p < regex.length; p++) {
            switch (regex[p]) {
                case 'i' -> options |= CASELESS;
                case 'm' -> options |= MULTILINE;
                case 's' -> options |= DOTALL;
                case 'x' -> options |= EXTENDED;
                case 'A' -> options |= ANCHORED;
                case 'D' -> options |= DOLLAR_ENDONLY;
                case 'U' -> options |= UNGREEDY;
                case 'u' -> options |= UTF | UCP | NEVER_BACKSLASH_C;
                case 'J' -> options |= DUPNAMES;
                case 'n' -> options |= NO_AUTO_CAPTURE;
                case 'r' -> extra |= EXTRA_CASELESS_RESTRICT;
                case 'S', 'X', ' ', '\n', '\r' -> {
                }
                case 0 -> throw new BadPattern("NUL byte is not a valid modifier");
                default -> throw new BadPattern("Unknown modifier '" + (char) regex[p] + "'");
            }
        }
        byte[] pattern = new byte[patternEnd - patternStart];
        System.arraycopy(regex, patternStart, pattern, 0, pattern.length);
        long t0 = probe != null && probe.timed() ? System.nanoTime() : 0;
        MemorySegment code = Native.compile(pattern, options, extra);
        try {
            int groups = Native.info(code, INFO_CAPTURECOUNT) + 1;
            boolean jit = Native.jitCompile(code);
            if (probe != null && probe.timed()) {
                probe.compiled(System.nanoTime() - t0);
            }
            return new Compiled(code, jit, (options & UTF) != 0, groups, Native.names(code, groups), pattern,
                    options, shared, StringCore.indexOf(pattern, new byte[]{'(', '*'}, 0, false) >= 0);
        } catch (RuntimeException | Error e) {
            Native.free(Native.CODE_FREE, code);
            throw e;
        }
    }

    private static boolean isSpace(byte b) {
        return b == ' ' || b >= 9 && b <= 13;
    }

    /** pcre_handle_exec_error: maps a PCRE2 match error to preg_last_error(). */
    private void execError(int rc) {
        if (rc == -47) {
            lastError = 2;
        } else if (rc == -53) {
            lastError = 3;
        } else if (rc <= -3 && rc >= -23) {
            lastError = 4;
        } else if (rc == -36) {
            lastError = 5;
        } else if (rc == -46) {
            lastError = 6;
        } else {
            lastError = 1;
        }
    }

    // ---- match values ----

    private static final byte[] NO_BYTES = new byte[0];
    private static final byte[] MARK = {'M', 'A', 'R', 'K'};
    /** "MARK" as a host string (an array key), made on first use. */
    private Object markKey;

    /** A string argument's value as a host string: the string itself, or zval_get_string's conversion. */
    private Object str(Object value) {
        return host.isString(value) ? value : host.string(host.toBytes(value));
    }

    private Object unmatched(long flags) {
        return (flags & UNMATCHED_AS_NULL) != 0 ? host.nil() : host.string(NO_BYTES);
    }

    private Object matchValue(Matcher m, int group, long flags) {
        int start = m.start(group);
        if (start < 0) {
            return unmatched(flags);
        }
        return host.string(m.subject, start, m.end(group) - start);
    }

    /** A group's entry (owned): its value, or [value, offset] with PREG_OFFSET_CAPTURE. */
    private Object entry(Matcher m, int group, boolean present, long flags) {
        Object value = present ? matchValue(m, group, flags) : unmatched(flags);
        if ((flags & OFFSET_CAPTURE) == 0) {
            return value;
        }
        Object pair = host.newArray(2);
        host.appendOwned(pair, value);
        host.appendOwned(pair, present ? (long) m.start(group) : -1L);
        return pair;
    }

    /**
     * populate_subpat_array: groups up to the last one that matched, plus all of them with UNMATCHED_AS_NULL. With
     * named groups of distinct names the hash is made at its size; a name used twice (?J) takes put()'s path. The
     * array is owned.
     */
    private Object groups(Matcher m, int count, long flags) {
        int last = (flags & UNMATCHED_AS_NULL) != 0 ? m.regex.groups : count;
        Object[] names = m.regex.names;
        if (m.regex.namedDistinct) {
            int entries = last;
            for (int i = 0; i < last; i++) {
                entries += names[i] != null ? 1 : 0;
            }
            Object hash = host.newHash(entries);
            for (int i = 0; i < last; i++) {
                Object value = entry(m, i, i < count, flags);
                if (names[i] != null) {
                    host.put(hash, names[i], value);
                }
                host.putOwned(hash, (long) i, value);
            }
            return mark(m, hash);
        }
        Object result = host.newArray(last);
        for (int i = 0; i < last; i++) {
            Object value = entry(m, i, i < count, flags);
            // add_named: of groups sharing a name (?J), the one that matched, else the first
            if (names[i] != null && (i < count && m.start(i) >= 0 || host.get(result, names[i]) == PhpHost.MISSING)) {
                host.put(result, names[i], value);
            }
            host.appendOwned(result, value);
        }
        return mark(m, result);
    }

    private Object markKey() {
        Object key = markKey;
        if (key == null) {
            key = host.string(MARK.clone());
            markKey = key;
        }
        return key;
    }

    /** The match's mark under "MARK", as populate_subpat_array adds it. */
    private Object mark(Matcher m, Object groups) {
        byte[] mark = m.regex.verbs ? Native.mark(m.matchData) : null;
        if (mark != null) {
            host.putOwned(groups, markKey(), host.string(mark));
        }
        return groups;
    }

    // ---- ext/filter's matches ----

    /**
     * FILTER_VALIDATE_REGEXP's and FILTER_VALIDATE_EMAIL's match (pcre_get_compiled_regex, then pcre2_match from
     * the start with no options, so a /u pattern checks the subject's UTF-8): 1 on a match, 0 on none or a match
     * error (which, unlike preg_*'s, leaves preg_last_error() alone), -1 when the pattern doesn't compile, with the
     * message of php-src's warning in warning[0].
     */
    public int filterMatch(Object regexString, byte[] subject, String[] warning) {
        Regex regex = compile(regexString, null, warning);
        if (regex == null) {
            return -1;
        }
        try (Matcher m = acquireMatcher(regex, subject)) {
            return m.match(0, 0) >= 0 ? 1 : 0;
        }
    }

    // ---- preg_match / preg_match_all ----

    /**
     * preg_match() (global false) and preg_match_all() of parsed arguments: pattern a host string, matches the
     * by-reference argument (null when not passed), assigned through {@link PhpHost#assign}.
     */
    public Object match(Object pattern, byte[] subject, Object matches, long flags, long offset, boolean global) {
        String function = global ? "preg_match_all" : "preg_match";
        if (offset == Long.MIN_VALUE) {
            throw host.error("ValueError", function + "(): Argument #5 ($offset) must be greater than "
                    + Long.MIN_VALUE);
        }
        Regex regex = compile(pattern, function);
        if (regex == null) {
            return Boolean.FALSE;
        }
        if (matches != null) {
            host.assign(matches, host.emptyArray());
        }
        long order = global ? PATTERN_ORDER : 0;
        if ((flags & 0xFF) != 0) {
            order = flags & 0xFF;
        }
        if (global ? order < PATTERN_ORDER || order > SET_ORDER : order != 0) {
            throw host.error("ValueError", function + "(): Argument #4 ($flags) must be a PREG_* constant");
        }
        flags &= ~0xFFL;
        lastError = 0;
        if (offset < 0) {
            offset = Math.max(0, subject.length + offset);
        }
        if (offset > subject.length) {
            lastError = 1;
            if (matches != null) {
                host.assign(matches, host.emptyArray());
            }
            return Boolean.FALSE;
        }
        Object[] sets = null;
        Object marks = null;
        Object setOrder = null;
        Object single = null;
        if (matches != null && global && order == PATTERN_ORDER) {
            sets = new Object[regex.groups];
            for (int i = 0; i < sets.length; i++) {
                sets[i] = host.newArray(0);
            }
        } else if (matches != null && global) {
            setOrder = host.newArray(0);
        }
        long matched = 0;
        try (Matcher m = acquireMatcher(regex, subject)) {
            long start = offset;
            int rc = m.match(start, m.firstOptions(start));
            while (true) {
                if (rc >= 0) {
                    matched++;
                    if (matches != null) {
                        if (sets != null) {
                            for (int i = 0; i < sets.length; i++) {
                                host.appendOwned(sets[i], entry(m, i, i < rc, flags));
                            }
                            byte[] mark = regex.verbs ? Native.mark(m.matchData) : null;
                            if (mark != null) {
                                if (marks == null) {
                                    marks = host.newArray(0);
                                }
                                host.putOwned(marks, matched - 1, host.string(mark));
                            }
                        } else if (setOrder != null) {
                            host.appendOwned(setOrder, groups(m, rc, flags));
                        } else {
                            single = groups(m, rc, flags);
                        }
                    }
                    if (!global) {
                        break;
                    }
                    int matchStart = m.start(0);
                    start = m.end(0);
                    if (start == matchStart) {
                        rc = m.match(start, NO_UTF_CHECK | NOTEMPTY_ATSTART | ANCHORED);
                        if (rc >= 0) {
                            continue;
                        }
                        if (rc != ERROR_NOMATCH) {
                            execError(rc);
                            break;
                        }
                        if (start >= subject.length) {
                            break;
                        }
                        start += m.unitLength((int) start);
                    }
                } else if (rc == ERROR_NOMATCH) {
                    break;
                } else {
                    execError(rc);
                    break;
                }
                rc = m.match(start, NO_UTF_CHECK);
            }
        }
        if (matches != null) {
            if (sets != null) {
                Object result = host.newArray(sets.length);
                for (int i = 0; i < sets.length; i++) {
                    if (regex.names[i] != null) {
                        host.put(result, regex.names[i], sets[i]);
                    }
                    host.appendOwned(result, sets[i]);
                }
                if (marks != null) {
                    host.putOwned(result, markKey(), marks);
                }
                host.assign(matches, result);
            } else {
                host.assign(matches, setOrder != null ? setOrder : single != null ? single : host.emptyArray());
            }
        }
        return lastError == 0 ? (Object) matched : Boolean.FALSE;
    }

    // ---- preg_replace / preg_filter / preg_replace_callback(_array) ----

    /**
     * The caller's callbacks for preg_replace_callback(_array): a callable is resolved once (zend_fcall_info_cache),
     * then every match calls the same target, whatever the callback calls in between.
     */
    public interface Callbacks {
        /** The resolved target of a callable, or null when it is not a valid callback. */
        Object resolve(Object callable);

        /** Calls a resolved target with a match's groups (borrowed); the result is owned. */
        Object matched(Object target, Object groups);
    }

    /**
     * preg_replace() and preg_filter() (filter: only the subjects something replaced) of parsed arguments: pattern,
     * replacement and subject are host strings or arrays; count the by-reference argument or null. The result is
     * owned.
     */
    public Object replace(String function, Object pattern, Object replacement, Object subject, long limit,
                          Object count, boolean filter) {
        if (host.isArray(replacement) && !host.isArray(pattern)) {
            throw host.error("TypeError", function + "(): Argument #1 ($pattern) must be of type array when "
                    + "argument #2 ($replacement) is an array, string given");
        }
        long[] counter = {0};
        lastError = 0;
        Object result = replaceSubjects(function, pattern, replacement, null, null, subject, limit, 0, counter,
                filter);
        return counted(result, count, counter[0]);
    }

    /** preg_replace_callback() of parsed arguments, its callback resolved by the caller (target). */
    public Object replaceCallback(Object pattern, Callbacks callbacks, Object target, Object subject, long limit,
                                  Object count, long flags) {
        long[] counter = {0};
        lastError = 0;
        Object result = replaceSubjects("preg_replace_callback", pattern, null, callbacks, target, subject, limit,
                flags, counter, false);
        return counted(result, count, counter[0]);
    }

    /**
     * The count stored into its by-reference argument (none: null), then the owned result handed out; a throw from
     * the store (the old value's destructor, a typed reference's TypeError) discards the result first.
     */
    private Object counted(Object result, Object count, long replaced) {
        if (count == null) {
            return result;
        }
        try {
            host.assign(count, replaced);
        } catch (RuntimeException | Error e) {
            PhpHost.propagate(host.released(result, e));
        }
        return result;
    }

    /**
     * preg_replace_callback_array(): each pattern => callback pair in turn over the subject(s), the callback
     * resolved when its pair is reached (a later invalid one throws after the earlier ones ran); null on a match
     * error, then count is left alone.
     */
    public Object replaceCallbackArray(Object patterns, Callbacks callbacks, Object subject, long limit,
                                       Object count, long flags) {
        long[] counter = {0};
        lastError = 0;
        Object current = host.retained(subject);
        for (int p = host.first(patterns); p >= 0; p = host.next(patterns, p)) {
            Object pattern = host.keyAt(patterns, p);
            if (!host.isString(pattern)) {
                host.release(current);
                throw host.error("TypeError", "preg_replace_callback_array(): Argument #1 ($pattern) must contain "
                        + "only string patterns as keys");
            }
            Object target = callbacks.resolve(host.valueAt(patterns, p));
            if (target == null) {
                host.release(current);
                throw host.error("TypeError", "preg_replace_callback_array(): Argument #1 ($pattern) must contain "
                        + "only valid callbacks");
            }
            Object next = null;
            Throwable pending = null;
            try {
                next = replaceSubjects("preg_replace_callback_array", pattern, null, callbacks, target, current,
                        limit, flags, counter, false);
            } catch (RuntimeException | Error e) {
                pending = e;
            }
            pending = host.released(current, pending);
            if (pending != null) {
                PhpHost.propagate(host.released(next, pending));
            }
            if (host.isNull(next)) {
                return next;
            }
            current = next;
        }
        return counted(current, count, counter[0]);
    }

    /** preg_replace_common / preg_replace_func_impl over a string or an array of subjects; the result is owned. */
    private Object replaceSubjects(String function, Object pattern, Object replacement, Callbacks callbacks,
                                   Object target, Object subject, long limit, long flags, long[] counter,
                                   boolean filter) {
        if (limit < 0) {
            limit = Long.MAX_VALUE;
        }
        if (!host.isArray(subject)) {
            long before = counter[0];
            Object replaced = replaceOne(function, pattern, replacement, callbacks, target, subject, limit, flags,
                    counter);
            return replaced == null || filter && counter[0] == before ? host.nil() : replaced;
        }
        Object out = host.newArray(0);
        try {
            for (int p = host.first(subject); p >= 0; p = host.next(subject, p)) {
                long before = counter[0];
                Object replaced = replaceOne(function, pattern, replacement, callbacks, target,
                        str(host.valueAt(subject, p)), limit, flags, counter);
                if (replaced != null && (!filter || counter[0] > before)) {
                    host.putOwned(out, host.keyAt(subject, p), replaced);
                }
            }
        } catch (RuntimeException | Error e) {
            host.release(out);
            throw e;
        }
        return out;
    }

    /** One subject through one pattern or an array of them; null on a match error. */
    private Object replaceOne(String function, Object pattern, Object replacement, Callbacks callbacks,
                              Object target, Object subject, long limit, long flags, long[] count) {
        if (!host.isArray(pattern)) {
            Regex regex = compile(pattern, function);
            return regex == null ? null
                    : replaceWith(regex, replacement, callbacks, target, subject, limit, flags, count);
        }
        Object replacements = callbacks == null && host.isArray(replacement) ? replacement : null;
        int r = replacements == null ? -1 : host.first(replacements);
        Object current = subject;
        for (int p = host.first(pattern); p >= 0; p = host.next(pattern, p)) {
            Object with = replacement;
            if (replacements != null) {
                with = r >= 0 ? host.valueAt(replacements, r) : host.string(NO_BYTES);
                r = r >= 0 ? host.next(replacements, r) : -1;
            }
            Regex regex = compile(str(host.valueAt(pattern, p)), function);
            current = regex == null ? null
                    : replaceWith(regex, with, callbacks, target, current, limit, flags, count);
            if (current == null) {
                return null;
            }
        }
        return current;
    }

    /** php_pcre_replace_impl and its callback twin; null on a match error. */
    private Object replaceWith(Regex regex, Object replacement, Callbacks callbacks, Object target,
                               Object subjectString, long limit, long flags, long[] count) {
        byte[] subject = host.bytes(subjectString);
        Template template = callbacks != null ? null : template(str(replacement));
        ByteSink out = null;
        try (Matcher m = acquireMatcher(regex, subject)) {
            int lastEnd = 0;
            long start = 0;
            int rc = m.match(start, m.firstOptions(0));
            while (true) {
                if (rc >= 0 && limit > 0) {
                    if (out == null) {
                        out = borrow(subject.length);
                    }
                    count[0]++;
                    int matchStart = m.start(0);
                    int matchEnd = m.end(0);
                    out.write(subject, lastEnd, matchStart - lastEnd);
                    if (callbacks != null) {
                        // the result is converted (its __toString may throw), then released (its destructor may
                        // throw too): the newer throw goes on with the older as its previous
                        Object groups = groups(m, rc, flags);
                        Object value = null;
                        Throwable pending = null;
                        try {
                            value = callbacks.matched(target, groups);
                        } catch (RuntimeException | Error e) {
                            pending = e;
                        }
                        pending = host.released(groups, pending);
                        if (pending == null) {
                            try {
                                out.write(host.toBytes(value));
                            } catch (RuntimeException | Error e) {
                                pending = e;
                            }
                        }
                        PhpHost.propagate(host.released(value, pending));
                    } else {
                        template.expand(out, m, rc);
                    }
                    limit--;
                    start = lastEnd = matchEnd;
                    if (matchStart == matchEnd) {
                        rc = m.match(start, NO_UTF_CHECK | NOTEMPTY_ATSTART | ANCHORED);
                        if (rc >= 0 && limit > 0) {
                            continue;
                        }
                        if (rc == ERROR_NOMATCH || rc >= 0) {
                            if (start >= subject.length) {
                                break;
                            }
                            start += m.unitLength((int) start);
                        } else {
                            execError(rc);
                            return null;
                        }
                    }
                } else if (rc == ERROR_NOMATCH || rc >= 0) {
                    break;
                } else {
                    execError(rc);
                    return null;
                }
                rc = m.match(start, NO_UTF_CHECK);
            }
            if (out == null) {
                return host.retained(subjectString);
            }
            out.write(subject, lastEnd, subject.length - lastEnd);
            return host.string(out.buffer(), 0, out.length());
        } finally {
            if (out != null) {
                giveBack(out);
            }
        }
    }

    /**
     * Buffers kept for reuse by preg_replace's document-sized outputs (ByteBuilder's pool, per request here): a
     * fresh buffer is zeroed on allocation, which cost more than the copying itself on 10 KB posts. Borrowing nests
     * (a callback may replace again).
     */
    private final java.util.ArrayDeque<ByteSink> pool = new java.util.ArrayDeque<>();
    private static final int POOLED_FROM = 4096;
    private static final int POOLED_LIMIT = 1 << 22;

    private ByteSink borrow(int expected) {
        if (expected < POOLED_FROM) {
            return new ByteSink(expected + 16);
        }
        ByteSink sink = pool.pollFirst();
        if (sink == null) {
            sink = new ByteSink(expected + expected / 4);
        }
        sink.reset();
        return sink;
    }

    private void giveBack(ByteSink sink) {
        if (sink.capacity() >= POOLED_FROM && sink.capacity() <= POOLED_LIMIT && pool.size() < 16) {
            pool.addFirst(sink);
        }
    }

    private void trimPool() {
        if (pool.isEmpty()) {
            return;
        }
        int kept = 0;
        java.util.Iterator<ByteSink> it = pool.iterator();
        while (it.hasNext()) {
            ByteSink sink = it.next();
            if (sink.capacity() > SubjectCache.MAX_WARM_BUFFER || kept >= 4) {
                it.remove();
            } else {
                kept++;
            }
        }
    }

    /**
     * A replacement template parsed once: literal chunks and group references (\n, $n, ${n}, n up to 99, with
     * php-src's preg_get_backref rules; a backslash before \ or $ makes it literal). ops holds a chunk length
     * (>= 0, the next bytes of text) or -(group + 1).
     */
    private static final class Template {
        final byte[] text;
        final int[] ops;

        private Template(byte[] text, int[] ops) {
            this.text = text;
            this.ops = ops;
        }

        static Template parse(byte[] template) {
            ByteSink text = new ByteSink(template.length);
            List<Integer> ops = new ArrayList<>();
            int chunkStart = 0;
            int i = 0;
            boolean lastWasBackslash = false;
            while (i < template.length) {
                byte c = template[i];
                if (c == '\\' || c == '$') {
                    if (lastWasBackslash) {
                        // \\ or \$: the escaping backslash (already in text) becomes this character
                        text.setLast(c);
                        i++;
                        lastWasBackslash = false;
                        continue;
                    }
                    int group = -1;
                    int j = i + 1;
                    boolean brace = c == '$' && j < template.length && template[j] == '{';
                    if (brace) {
                        j++;
                    }
                    if (i + 1 < template.length && j < template.length && isDigit(template[j])) {
                        group = template[j++] - '0';
                        if (j < template.length && isDigit(template[j])) {
                            group = group * 10 + template[j++] - '0';
                        }
                        if (brace) {
                            if (j < template.length && template[j] == '}') {
                                j++;
                            } else {
                                group = -1;
                            }
                        }
                    }
                    if (group >= 0) {
                        ops.add(text.length() - chunkStart);
                        chunkStart = text.length();
                        ops.add(-(group + 1));
                        i = j;
                        lastWasBackslash = false;
                        continue;
                    }
                }
                text.write(c);
                i++;
                lastWasBackslash = c == '\\';
            }
            ops.add(text.length() - chunkStart);
            int[] opArray = new int[ops.size()];
            for (int k = 0; k < opArray.length; k++) {
                opArray[k] = ops.get(k);
            }
            return new Template(text.toByteArray(), opArray);
        }

        void expand(ByteSink out, Matcher m, int count) {
            int position = 0;
            for (int op : ops) {
                if (op >= 0) {
                    out.write(text, position, op);
                    position += op;
                } else {
                    int group = -op - 1;
                    if (group < count && m.start(group) >= 0) {
                        out.write(m.subject, m.start(group), m.end(group) - m.start(group));
                    }
                }
            }
        }
    }

    private static boolean isDigit(byte b) {
        return b >= '0' && b <= '9';
    }

    // ---- preg_split, preg_quote, preg_grep ----

    /** preg_split() of parsed arguments; the array is owned. */
    public Object split(Object pattern, byte[] subject, long limit, long flags) {
        Regex regex = compile(pattern, "preg_split");
        if (regex == null) {
            return Boolean.FALSE;
        }
        boolean noEmpty = (flags & SPLIT_NO_EMPTY) != 0;
        boolean delimCapture = (flags & SPLIT_DELIM_CAPTURE) != 0;
        boolean offsetCapture = (flags & SPLIT_OFFSET_CAPTURE) != 0;
        if (limit == 0) {
            limit = -1;
        }
        lastError = 0;
        Object result = host.newArray(0);
        int lastMatch = 0;
        try (Matcher m = acquireMatcher(regex, subject)) {
            long start = 0;
            int options = m.firstOptions(0);
            boolean retried = false;
            int rc = 0;
            while (limit == -1 || limit > 1) {
                if (!retried) {
                    rc = m.match(start, options);
                    options = NO_UTF_CHECK;
                }
                retried = false;
                if (rc == ERROR_NOMATCH) {
                    break;
                }
                if (rc < 0) {
                    execError(rc);
                    host.release(result);
                    return Boolean.FALSE;
                }
                int matchStart = m.start(0);
                int matchEnd = m.end(0);
                if (!noEmpty || matchStart != lastMatch) {
                    addPiece(result, subject, lastMatch, matchStart, offsetCapture);
                    if (limit != -1) {
                        limit--;
                    }
                }
                if (delimCapture) {
                    for (int i = 1; i < rc; i++) {
                        int s = m.start(i);
                        int e = m.end(i);
                        if (!noEmpty || s != e) {
                            addPiece(result, subject, Math.max(s, 0), Math.max(e, 0), offsetCapture);
                        }
                    }
                }
                start = lastMatch = matchEnd;
                if (matchStart == matchEnd) {
                    if (limit != -1 && limit <= 1) {
                        break;
                    }
                    rc = m.match(start, NO_UTF_CHECK | NOTEMPTY_ATSTART | ANCHORED);
                    if (rc >= 0) {
                        retried = true;
                        continue;
                    }
                    if (rc != ERROR_NOMATCH) {
                        execError(rc);
                        host.release(result);
                        return Boolean.FALSE;
                    }
                    if (start >= subject.length) {
                        break;
                    }
                    start += m.unitLength((int) start);
                }
            }
        }
        if (!noEmpty || lastMatch < subject.length) {
            addPiece(result, subject, lastMatch, subject.length, offsetCapture);
        }
        return result;
    }

    private void addPiece(Object result, byte[] subject, int from, int to, boolean offsetCapture) {
        Object piece = host.string(subject, from, to - from);
        if (!offsetCapture) {
            host.appendOwned(result, piece);
            return;
        }
        Object pair = host.newArray(2);
        host.appendOwned(pair, piece);
        host.appendOwned(pair, (long) from);
        host.appendOwned(result, pair);
    }

    /** preg_quote(): delimiter is the delimiter argument's bytes, null when none was passed (or null). */
    public static byte[] quote(byte[] bytes, byte[] delimiter) {
        int delim = delimiter != null && delimiter.length > 0 ? delimiter[0] & 0xFF : -1;
        ByteSink out = new ByteSink(bytes.length + 8);
        for (byte b : bytes) {
            if (b == 0) {
                out.write(new byte[]{'\\', '0', '0', '0'});
                continue;
            }
            if (".\\+*?[^]$(){}=!<>|:-#".indexOf(b) >= 0 || (b & 0xFF) == delim) {
                out.write('\\');
            }
            out.write(b);
        }
        return out.toByteArray();
    }

    /** preg_grep() of parsed arguments; the array is owned, its elements copied as zend_hash_update copies them. */
    public Object grep(Object pattern, Object input, long flags) {
        Regex regex = compile(pattern, "preg_grep");
        if (regex == null) {
            return Boolean.FALSE;
        }
        boolean invert = (flags & 1) != 0;
        lastError = 0;
        Object result = host.newArray(0);
        try {
            for (int p = host.first(input); p >= 0; p = host.next(input, p)) {
                Object value = host.valueAt(input, p);
                int rc;
                try (Matcher m = acquireMatcher(regex, host.toBytes(value))) {
                    rc = m.match(0, m.firstOptions(0));
                }
                if (rc < 0 && rc != ERROR_NOMATCH) {
                    execError(rc);
                    break;
                }
                if ((rc >= 0) != invert) {
                    host.copyElement(result, host.keyAt(input, p), input, p);
                }
            }
            return result;
        } catch (RuntimeException | Error e) {
            // the elements copied so far go with it (an element's __toString threw)
            host.release(result);
            throw e;
        }
    }

    // ---- the PCRE2 library ----

    /**
     * Downcalls into libpcre2-8, through the project's one binding mechanism ({@link NativeLibrary}: bound handles
     * on the JVM, constants in a native image). Set the library with -Dphp.pcre2=<path>; the default is the
     * platform's name.
     */
    private static final class Native {
        private static final NativeLibrary PCRE2 = NativeLibrary.named("php.pcre2", "libpcre2-8.so.0",
                "libpcre2-8-0.dll");
        /** PCRE2_SIZE. */
        private static final ValueLayout SIZE = NativeLibrary.SIZE_T;
        private static final MethodHandle COMPILE = handle("pcre2_compile_8", ValueLayout.ADDRESS,
                ValueLayout.ADDRESS, SIZE, ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.ADDRESS,
                ValueLayout.ADDRESS);
        private static final MethodHandle JIT_COMPILE = handle("pcre2_jit_compile_8", ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT);
        private static final MethodHandle MATCH_DATA = handle("pcre2_match_data_create_from_pattern_8",
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS);
        /*
         * The match downcalls are ordinary ones on subjects copied to native memory (SubjectCache). Critical
         * downcalls were measured slower on WordPress (wiki/gate-1.md): on native subjects wpautop and wptexturize
         * lost ~40% (the critical stub skips vzeroupper, so PCRE2's SSE code runs with dirty upper vector halves);
         * on the Java arrays themselves preg_split and preg_match_all lost 2-3x (the GC pins the array per call).
         */
        private static final FunctionDescriptor MATCH_SIGNATURE = FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.ADDRESS, SIZE, SIZE, ValueLayout.JAVA_INT, ValueLayout.ADDRESS,
                ValueLayout.ADDRESS);
        private static final MethodHandle MATCH = PCRE2.downcall("pcre2_match_8", MATCH_SIGNATURE);
        /** pcre2_jit_match: the JIT fast path without pcre2_match's argument checks, as php-src calls it. */
        private static final MethodHandle JIT_MATCH = PCRE2.downcall("pcre2_jit_match_8", MATCH_SIGNATURE);
        private static final MethodHandle OVECTOR = handle("pcre2_get_ovector_pointer_8", ValueLayout.ADDRESS,
                ValueLayout.ADDRESS);
        private static final MethodHandle PATTERN_INFO = handle("pcre2_pattern_info_8", ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT, ValueLayout.ADDRESS);
        private static final MethodHandle ERROR_MESSAGE = handle("pcre2_get_error_message_8", ValueLayout.JAVA_INT,
                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, SIZE);
        private static final MethodHandle MATCH_CONTEXT = handle("pcre2_match_context_create_8", ValueLayout.ADDRESS,
                ValueLayout.ADDRESS);
        private static final MethodHandle SET_MATCH_LIMIT = handle("pcre2_set_match_limit_8", ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT);
        private static final MethodHandle SET_DEPTH_LIMIT = handle("pcre2_set_depth_limit_8", ValueLayout.JAVA_INT,
                ValueLayout.ADDRESS, ValueLayout.JAVA_INT);
        private static final MethodHandle JIT_STACK = handle("pcre2_jit_stack_create_8", ValueLayout.ADDRESS,
                SIZE, SIZE, ValueLayout.ADDRESS);
        private static final MethodHandle JIT_STACK_ASSIGN = PCRE2.downcall("pcre2_jit_stack_assign_8",
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS));
        private static final MethodHandle COMPILE_CONTEXT = handle("pcre2_compile_context_create_8",
                ValueLayout.ADDRESS, ValueLayout.ADDRESS);
        private static final MethodHandle SET_COMPILE_EXTRA_OPTIONS = handle("pcre2_set_compile_extra_options_8",
                ValueLayout.JAVA_INT, ValueLayout.ADDRESS, ValueLayout.JAVA_INT);
        private static final MethodHandle GET_MARK = handle("pcre2_get_mark_8", ValueLayout.ADDRESS,
                ValueLayout.ADDRESS);
        static final MethodHandle COMPILE_CONTEXT_FREE = freeHandle("pcre2_compile_context_free_8");
        static final MethodHandle CODE_FREE = freeHandle("pcre2_code_free_8");
        static final MethodHandle MATCH_DATA_FREE = freeHandle("pcre2_match_data_free_8");
        static final MethodHandle MATCH_CONTEXT_FREE = freeHandle("pcre2_match_context_free_8");
        static final MethodHandle JIT_STACK_FREE = freeHandle("pcre2_jit_stack_free_8");
        private static final MethodHandle MALLOC = NativeLibrary.LIBC.downcall("malloc",
                FunctionDescriptor.of(ValueLayout.ADDRESS, SIZE));
        static final MethodHandle FREE = NativeLibrary.LIBC.downcall("free",
                FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));

        static MemorySegment alloc(long size) {
            try {
                MemorySegment pointer = (MemorySegment) MALLOC.invokeExact(size);
                if (pointer.equals(MemorySegment.NULL)) {
                    throw new OutOfMemoryError("malloc(" + size + ") returned NULL");
                }
                return pointer.reinterpret(size);
            } catch (Error e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        private static MethodHandle handle(String name, ValueLayout result, ValueLayout... arguments) {
            return PCRE2.downcall(name, FunctionDescriptor.of(result, arguments));
        }

        private static MethodHandle freeHandle(String name) {
            return PCRE2.downcall(name, FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
        }

        static void free(MethodHandle free, MemorySegment pointer) {
            try {
                free.invokeExact(pointer);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        /** php-src's 32K..192K JIT stack; one per context, as only one thread matches with it at a time. */
        static MemorySegment jitStack() {
            try {
                return (MemorySegment) JIT_STACK.invokeExact(32L * 1024, 192L * 1024, MemorySegment.NULL);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        /** A match context with pcre.backtrack_limit and pcre.recursion_limit's defaults, matching on stack. */
        static MemorySegment matchContext(MemorySegment stack) {
            MemorySegment context = MemorySegment.NULL;
            try {
                context = (MemorySegment) MATCH_CONTEXT.invokeExact(MemorySegment.NULL);
                int ignored = (int) SET_MATCH_LIMIT.invokeExact(context, 1_000_000);
                ignored = (int) SET_DEPTH_LIMIT.invokeExact(context, 100_000);
                JIT_STACK_ASSIGN.invokeExact(context, MemorySegment.NULL, stack);
                return context;
            } catch (Throwable t) {
                free(MATCH_CONTEXT_FREE, context);
                throw new IllegalStateException(t);
            }
        }

        static MemorySegment compile(byte[] pattern, int options, int extra) {
            MemorySegment context = MemorySegment.NULL;
            try (Arena arena = Arena.ofConfined()) {
                context = (MemorySegment) COMPILE_CONTEXT.invokeExact(MemorySegment.NULL);
                int ignored = (int) SET_COMPILE_EXTRA_OPTIONS.invokeExact(context, extra);
                MemorySegment source = arena.allocate(Math.max(1, pattern.length));
                MemorySegment.copy(pattern, 0, source, ValueLayout.JAVA_BYTE, 0, pattern.length);
                MemorySegment errorCode = arena.allocate(ValueLayout.JAVA_INT);
                MemorySegment errorOffset = arena.allocate(ValueLayout.JAVA_LONG);
                MemorySegment code = (MemorySegment) COMPILE.invokeExact(source, (long) pattern.length, options,
                        errorCode, errorOffset, context);
                if (code.equals(MemorySegment.NULL)) {
                    MemorySegment message = arena.allocate(256);
                    int error = errorCode.get(ValueLayout.JAVA_INT, 0);
                    ignored = (int) ERROR_MESSAGE.invokeExact(error, message, 256L);
                    // PCRE2_ERROR_BACKSLASH_C_CALLER_DISABLED: /u's PCRE2_NEVER_BACKSLASH_C
                    throw new BadPattern("Compilation failed: " + (error == 183
                            ? "using \\C is incompatible with the 'u' modifier" : message.getString(0)) + " at offset "
                            + errorOffset.get(ValueLayout.JAVA_LONG, 0));
                }
                return code;
            } catch (BadPattern e) {
                throw e;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            } finally {
                free(COMPILE_CONTEXT_FREE, context);
            }
        }

        /** JIT-compiles the pattern; false (with a warning) when JIT isn't available, so matching is interpreted. */
        static boolean jitCompile(MemorySegment code) {
            try (Arena arena = Arena.ofConfined()) {
                int rc = (int) JIT_COMPILE.invokeExact(code, JIT_COMPLETE);
                if (rc != 0) {
                    System.err.println("warning: pcre2_jit_compile failed (" + rc + "), matching interpreted");
                    return false;
                }
                // as php-src: JIT code only if there is some ((*NO_JIT) compiles none)
                MemorySegment size = arena.allocate(ValueLayout.JAVA_LONG);
                return (int) PATTERN_INFO.invokeExact(code, INFO_JITSIZE, size) == 0
                        && size.get(ValueLayout.JAVA_LONG, 0) > 0;
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        static int info(MemorySegment code, int what) {
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment where = arena.allocate(ValueLayout.JAVA_INT);
                int rc = (int) PATTERN_INFO.invokeExact(code, what, where);
                if (rc != 0) {
                    throw new IllegalStateException("pcre2_pattern_info " + what + " failed: " + rc);
                }
                return where.get(ValueLayout.JAVA_INT, 0);
            } catch (Throwable t) {
                throw t instanceof RuntimeException e ? e : new IllegalStateException(t);
            }
        }

        /** Group names by group number from the name table (entries: 2-byte big-endian number, NUL-ended name). */
        static byte[][] names(MemorySegment code, int groups) {
            byte[][] names = new byte[groups][];
            int count = info(code, INFO_NAMECOUNT);
            if (count == 0) {
                return names;
            }
            int entrySize = info(code, INFO_NAMEENTRYSIZE);
            try (Arena arena = Arena.ofConfined()) {
                MemorySegment where = arena.allocate(ValueLayout.ADDRESS);
                int ignored = (int) PATTERN_INFO.invokeExact(code, INFO_NAMETABLE, where);
                MemorySegment table = where.get(ValueLayout.ADDRESS, 0).reinterpret((long) count * entrySize);
                for (int i = 0; i < count; i++) {
                    long base = (long) i * entrySize;
                    int group = (table.get(ValueLayout.JAVA_BYTE, base) & 0xFF) << 8
                            | table.get(ValueLayout.JAVA_BYTE, base + 1) & 0xFF;
                    names[group] = table.getString(base + 2).getBytes(StandardCharsets.UTF_8);
                }
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
            return names;
        }

        static MemorySegment createMatchData(MemorySegment code) {
            try {
                return (MemorySegment) MATCH_DATA.invokeExact(code, MemorySegment.NULL);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        /** pcre2_get_mark: the last (*MARK) name the match passed, or null. */
        static byte[] mark(MemorySegment matchData) {
            try {
                MemorySegment mark = (MemorySegment) GET_MARK.invokeExact(matchData);
                return mark.equals(MemorySegment.NULL) ? null : mark.reinterpret(256).getString(0).getBytes(StandardCharsets.UTF_8);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        static MemorySegment ovector(MemorySegment matchData, int groups) {
            try {
                MemorySegment pointer = (MemorySegment) OVECTOR.invokeExact(matchData);
                return pointer.reinterpret(16L * groups);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }

        /**
         * One match. Like php-src, a JIT-compiled pattern matched with no options but NO_UTF_CHECK takes
         * pcre2_jit_match; the first UTF-checked match and anchored retries after an empty match take pcre2_match.
         */
        static int match(MemorySegment code, boolean jit, MemorySegment subject, long length, long start,
                         int options, MemorySegment matchData, MemorySegment matchContext) {
            try {
                if (jit && options == NO_UTF_CHECK) {
                    return (int) JIT_MATCH.invokeExact(code, subject, length, start, options, matchData,
                            matchContext);
                }
                return (int) MATCH.invokeExact(code, subject, length, start, options, matchData, matchContext);
            } catch (Throwable t) {
                throw new IllegalStateException(t);
            }
        }
    }
}
