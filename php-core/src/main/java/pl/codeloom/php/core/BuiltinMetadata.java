package pl.codeloom.php.core;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * php-src's arginfo for its internal functions and methods, the one source of builtin signatures for both
 * backends: arity.txt ({required, maximum} argument counts, tools/builtin-arity.php) and params.txt (parameter
 * names, by-reference and variadic marks, tools/builtin-params.php). Truffle's Registry checks calls against the
 * counts; B1's B1BuiltinRegistry takes its parameter names and by-reference masks from here as well.
 */
public final class BuiltinMetadata {
    private BuiltinMetadata() {
    }

    /**
     * A function's signature: its required and maximum argument counts (max is Integer.MAX_VALUE for a variadic
     * one), its parameter names, and its by-reference mask as Registry spells it ('0' by value, '1' by reference,
     * '2' by reference when a variable is passed, a trailing '*' for a by-reference variadic tail).
     */
    public record Signature(String name, int required, int max, String[] params, String refMask, boolean variadic) {
        /** Whether parameter {@code index} (0-based) is taken by reference, the variadic tail included. */
        public boolean byRef(int index) {
            boolean tail = refMask.endsWith("*");
            int fixed = tail ? refMask.length() - 1 : refMask.length();
            if (index < fixed) {
                return refMask.charAt(index) != '0';
            }
            return tail;
        }
    }

    /** The functions whose by-reference parameters accept values too (ZEND_SEND_PREFER_REF). */
    private static final java.util.Set<String> PREFER_REF = java.util.Set.of("array_multisort", "extract");

    private static final Map<String, int[]> ARITY;
    private static final Map<String, String> DECLARED;
    private static final Map<String, Signature> SIGNATURES;

    static {
        Map<String, int[]> arity = new HashMap<>();
        Map<String, String> declared = new HashMap<>();
        String table = new String(Resources.read("arity.txt"), StandardCharsets.US_ASCII);
        for (String line : table.split("\n")) {
            String[] parts = line.split(" ");
            int max = Integer.parseInt(parts[2]);
            arity.put(Ascii.lower(parts[0]), new int[] {Integer.parseInt(parts[1]), max < 0 ? Integer.MAX_VALUE : max});
            if (parts.length > 3) {
                declared.put(Ascii.lower(parts[0]), parts[3]);
            }
        }
        Map<String, Signature> signatures = new HashMap<>();
        for (String line : new String(Resources.read("params.txt"), StandardCharsets.UTF_8).split("\n")) {
            String[] fields = line.split("\t", -1);
            String name = fields[0];
            String[] params = fields[2].isEmpty() ? new String[0] : fields[2].split(",");
            StringBuilder mask = new StringBuilder();
            boolean variadic = false;
            boolean refTail = false;
            for (int i = 0; i < params.length; i++) {
                String param = params[i];
                boolean ref = param.startsWith("&");
                if (ref) {
                    param = param.substring(1);
                }
                if (param.startsWith("...")) {
                    variadic = true;
                    refTail = ref;
                    param = param.substring(3);
                } else {
                    mask.append(ref ? (PREFER_REF.contains(name) ? '2' : '1') : '0');
                }
                params[i] = param;
            }
            String refMask = refTail ? mask + "*" : stripByValue(mask.toString());
            int[] counts = arity.get(name);
            int max = counts != null ? counts[1] : variadic ? Integer.MAX_VALUE : params.length;
            signatures.put(name, new Signature(name, Integer.parseInt(fields[1]), max, params, refMask, variadic));
        }
        ARITY = Collections.unmodifiableMap(arity);
        DECLARED = Collections.unmodifiableMap(declared);
        SIGNATURES = Collections.unmodifiableMap(signatures);
    }

    /** A mask without trailing by-value parameters ("0001" stays, "0100" is "01"): Registry's spelling. */
    private static String stripByValue(String mask) {
        int end = mask.length();
        while (end > 0 && mask.charAt(end - 1) == '0') {
            end--;
        }
        return mask.substring(0, end);
    }

    /**
     * php-src's {required, maximum} argument counts of an internal function ("name") or method ("Class::name"),
     * or null for one the reference PHP doesn't have.
     */
    public static int[] arity(String name) {
        return ARITY.get(Ascii.lower(name));
    }

    /** The name php-src's messages give a function or method: "Class::name" of the class declaring it. */
    public static String declaredName(String name) {
        String lower = Ascii.lower(name);
        return DECLARED.getOrDefault(lower, name);
    }

    /** An internal function's signature by folded name, or null for one the reference PHP doesn't have. */
    public static Signature signature(String lowerName) {
        return SIGNATURES.get(lowerName);
    }

    /**
     * Whether php-src knows the default of an internal function's optional parameter (folded name, 0-based index).
     * named-params.txt marks the ones it doesn't ("=?", Reflection's isDefaultValueAvailable() false), which a named
     * call can't skip: zend_handle_undef_args' "must be passed explicitly, because the default value is not known".
     */
    public static boolean defaultKnown(String lowerName, int index) {
        boolean[] unknown = UnknownDefaults.TABLE.get(lowerName);
        return unknown == null || index >= unknown.length || !unknown[index];
    }

    /** named-params.txt's unknown defaults, read on the first named call that skips a parameter. */
    private static final class UnknownDefaults {
        static final Map<String, boolean[]> TABLE = load();

        private static Map<String, boolean[]> load() {
            Map<String, boolean[]> table = new HashMap<>();
            for (String line : new String(Resources.read("named-params.txt"), StandardCharsets.US_ASCII).split("\n")) {
                if (!line.contains("=?")) {
                    continue;
                }
                String[] parts = line.split("\t");
                boolean[] unknown = new boolean[parts.length - 1];
                for (int i = 1; i < parts.length; i++) {
                    unknown[i - 1] = parts[i].endsWith("=?");
                }
                table.put(Ascii.lower(parts[0]), unknown);
            }
            return Collections.unmodifiableMap(table);
        }
    }
}
