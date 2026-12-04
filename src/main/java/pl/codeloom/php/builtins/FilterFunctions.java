package pl.codeloom.php.builtins;

import com.oracle.truffle.api.CompilerDirectives.TruffleBoundary;
import com.oracle.truffle.api.strings.TruffleString;
import pl.codeloom.php.PhpContext;
import pl.codeloom.php.core.FilterCore;
import pl.codeloom.php.core.PhpHost;
import pl.codeloom.php.runtime.Convert;
import pl.codeloom.php.runtime.PhpArray;
import pl.codeloom.php.runtime.PhpError;
import pl.codeloom.php.runtime.PhpRef;
import pl.codeloom.php.runtime.SourceLocation;
import pl.codeloom.php.runtime.Str;

import java.util.function.Predicate;

/**
 * ext/filter on Truffle PHP: zend_parse_parameters through {@link Args}, then the shared core's {@link FilterCore}
 * (B1's too) does the filtering; {@link Input} and {@code filter.default} stay with Truffle's SAPI startup.
 */
final class FilterFunctions {
    private FilterFunctions() {
    }

    static final long DEFAULT = FilterCore.DEFAULT;

    static void register(Registry r) {
        r.fn("filter_has_var", FilterFunctions::filterHasVar);
        r.fn("filter_input", FilterFunctions::filterInput);
        r.fn("filter_var", FilterFunctions::filterVar);
        r.fn("filter_input_array", FilterFunctions::filterInputArray);
        r.fn("filter_var_array", FilterFunctions::filterVarArray);
        r.fn("filter_list", (context, a) -> {
            Args.arity(a, "filter_list", 0, 0);
            return FilterCore.filterList(TruffleCoreHost.of(context));
        });
        r.fn("filter_id", (context, a) -> {
            Args.arity(a, "filter_id", 1, 1);
            TruffleString name = Args.string(context, a, 0, "filter_id", "name", false);
            return FilterCore.filterId(Str.readBytes(name));
        });
    }

    private static PhpArray arrayOrNull(Object[] a, int index) {
        return Args.get(a, index) instanceof PhpArray array ? array : null;
    }

    private static long arrayOrLong(PhpContext context, Object[] a, int index, String function, String name,
                                    long missing) {
        if (!Args.has(a, index)) {
            return missing;
        }
        return Args.get(a, index) instanceof PhpArray ? 0
                : Args.integer(context, a, index, function, name, "array|int");
    }

    @TruffleBoundary
    private static Object filterVar(PhpContext context, Object[] a) {
        Args.arity(a, "filter_var", 1, 3);
        Object data = Args.get(a, 0);
        long filter = Args.has(a, 1) ? Args.integer(context, a, 1, "filter_var", "filter", "int") : DEFAULT;
        long argsLong = arrayOrLong(context, a, 2, "filter_var", "options", 0);
        PhpArray args = arrayOrNull(a, 2);
        return FilterCore.filterVar(TruffleCoreHost.of(context), data, filter, args, argsLong);
    }

    @TruffleBoundary
    private static Object filterVarArray(PhpContext context, Object[] a) {
        Args.arity(a, "filter_var_array", 1, 3);
        if (!(Args.get(a, 0) instanceof PhpArray input)) {
            throw Args.typeError("filter_var_array", 1, "array", "array", Args.get(a, 0));
        }
        long op = arrayOrLong(context, a, 1, "filter_var_array", "options", DEFAULT);
        PhpArray definition = arrayOrNull(a, 1);
        boolean addEmpty = !Args.has(a, 2) || Args.bool(context, a, 2, "filter_var_array", "add_empty");
        return FilterCore.filterVarArray(TruffleCoreHost.of(context), input, definition, op, addEmpty);
    }

    @TruffleBoundary
    private static Object filterInput(PhpContext context, Object[] a) {
        Args.arity(a, "filter_input", 2, 4);
        long type = Args.integer(context, a, 0, "filter_input", "type", "int");
        TruffleString name = Args.string(context, a, 1, "filter_input", "var_name", false);
        long filter = Args.has(a, 2) ? Args.integer(context, a, 2, "filter_input", "filter", "int") : DEFAULT;
        long argsLong = arrayOrLong(context, a, 3, "filter_input", "options", 0);
        PhpArray args = arrayOrNull(a, 3);
        return FilterCore.filterInput(TruffleCoreHost.of(context), type, name, Str.readBytes(name), filter, args,
                argsLong);
    }

    @TruffleBoundary
    private static Object filterHasVar(PhpContext context, Object[] a) {
        Args.arity(a, "filter_has_var", 2, 2);
        long type = Args.integer(context, a, 0, "filter_has_var", "input_type", "int");
        TruffleString name = Args.string(context, a, 1, "filter_has_var", "var_name", false);
        return FilterCore.filterHasVar(TruffleCoreHost.of(context), type, name, Str.readBytes(name));
    }

    @TruffleBoundary
    private static Object filterInputArray(PhpContext context, Object[] a) {
        Args.arity(a, "filter_input_array", 1, 3);
        long type = Args.integer(context, a, 0, "filter_input_array", "type", "int");
        long op = arrayOrLong(context, a, 1, "filter_input_array", "options", DEFAULT);
        PhpArray definition = arrayOrNull(a, 1);
        boolean addEmpty = !Args.has(a, 2) || Args.bool(context, a, 2, "filter_input_array", "add_empty");
        return FilterCore.filterInputArray(TruffleCoreHost.of(context), type, definition, op, addEmpty);
    }

    // ---- the request's input ----

    /**
     * What filter_input() and filter_has_var() read: the variables as the SAPI registered them at the start of the
     * request (the copies php-src's input filter keeps, IF_G(get_array)...), whatever the script does to the
     * superglobals later. An array no variable came in for is null (php-src leaves it undefined), as INPUT_GET is
     * under the CLI.
     */
    static final class Input {
        PhpArray get;
        PhpArray post;
        PhpArray cookie;
        private PhpArray server;
        private boolean cgi;
        private PhpArray serverInput;
        PhpArray env;

        static PhpArray kept(PhpArray array) {
            array.addHolder();
            return array;
        }

        void globals(PhpArray server, PhpArray env, boolean cgi) {
            this.server = kept(server);
            this.env = kept(env);
            this.cgi = cgi;
        }

        PhpArray server() {
            if (serverInput == null && server != null) {
                PhpArray input = new PhpArray();
                if (cgi) {
                    for (int p = server.firstPosition(); p >= 0; p = server.nextPosition(p)) {
                        if (serverInput(server.keyAt(p))) {
                            input.put(server.keyAt(p), server.valueAt(p));
                        }
                    }
                } else {
                    for (String name : CLI_SERVER_INPUT) {
                        Object value = server.get(Str.of(name));
                        if (value != null) {
                            input.put(Str.of(name), value);
                        }
                    }
                }
                serverInput = input;
            }
            return serverInput;
        }

        boolean serverInput(Object key) {
            String name = key instanceof TruffleString s ? Str.java(s) : "";
            if (cgi) {
                return !name.equals("REQUEST_TIME") && !name.equals("REQUEST_TIME_FLOAT");
            }
            for (String input : CLI_SERVER_INPUT) {
                if (input.equals(name)) {
                    return true;
                }
            }
            return false;
        }

        private static final String[] CLI_SERVER_INPUT = {"PHP_SELF", "SCRIPT_NAME", "SCRIPT_FILENAME",
                "PATH_TRANSLATED", "DOCUMENT_ROOT"};
    }

    // ---- filter.default ----

    private static final SourceLocation NO_ACTIVE_FILE = new SourceLocation("[no active file]", 0);

    static long idOfName(String name) {
        return FilterCore.idOfName(name);
    }

    static PhpArray registeredArray(PhpContext context, PhpArray raw, Predicate<Object> registered) {
        BuiltinState state = context.builtinState();
        if (context.ini().defaultFilter() == DEFAULT || state.startupFailure != 0) {
            return raw;
        }
        Throwable[] pending = new Throwable[1];
        PhpArray result = throughDefaultFilter(context, "(null)", true, pending, raw, registered, false);
        if (pending[0] instanceof PhpError error) {
            error.placeIfUnplaced(NO_ACTIVE_FILE);
        }
        PhpHost.propagate(pending[0]);
        return result;
    }

    static PhpError startupError(long filter) {
        PhpError error = filter == FilterCore.CALLBACK
                ? new PhpError("TypeError", "(null)(): Option must be a valid callback")
                : new PhpError("ValueError", "(null)(): \"regexp\" option is missing");
        error.placeIfUnplaced(NO_ACTIVE_FILE);
        return error;
    }

    static void parsedString(PhpContext context, PhpArray parsed, PhpRef result) {
        if (context.ini().defaultFilter() == DEFAULT) {
            result.set(parsed);
            return;
        }
        Throwable[] pending = new Throwable[1];
        result.set(throughDefaultFilter(context, "parse_str", false, pending, parsed, key -> true, true));
        PhpHost.propagate(pending[0]);
    }

    private static PhpArray throughDefaultFilter(PhpContext context, String function, boolean startup,
                                                 Throwable[] pending, PhpArray raw, Predicate<Object> registered,
                                                 boolean strings) {
        Ini ini = context.ini();
        TruffleCoreHost host = TruffleCoreHost.of(context);
        PhpArray copy = raw.copy();
        for (int p = copy.firstPosition(); p >= 0; p = copy.nextPosition(p)) {
            Object key = copy.keyAt(p);
            Object value = copy.valueAt(p);
            if (!registered.test(key) || value instanceof TruffleString s && Str.length(s) == 0) {
                continue;
            }
            long filter = ini.defaultFilter();
            if (value instanceof PhpArray nested) {
                value = throughDefaultFilter(context, function, startup, pending, nested, k -> true, strings);
            } else if (startup && (filter == FilterCore.CALLBACK || filter == FilterCore.VALIDATE_REGEXP)) {
                context.builtinState().startupFailure = filter;
                return copy;
            } else {
                value = FilterCore.filterDefaultScalar(host, function, pending, value, filter,
                        ini.defaultFilterFlags());
                if (pending[0] instanceof PhpError error && startup) {
                    error.placeIfUnplaced(NO_ACTIVE_FILE);
                }
                if (strings) {
                    value = Convert.toStr(value);
                }
            }
            copy.put(key, value);
        }
        return copy;
    }
}
