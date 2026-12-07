package pl.codeloom.php.builtins;

import pl.codeloom.php.PhpContext;
import pl.codeloom.php.PhpLanguage;
import pl.codeloom.php.core.BuiltinMetadata;
import pl.codeloom.php.nodes.call.BuiltinDefaultsRootNode;
import pl.codeloom.php.nodes.call.BuiltinRootNode;
import pl.codeloom.php.runtime.PhpFunction;
import pl.codeloom.php.runtime.Str;

import java.util.ArrayList;
import java.util.List;

/**
 * Builds the language-level built-in functions and methods, once per language: every context declares the same
 * PhpFunction objects, so their call targets (and compiled code) are shared.
 */
public final class Registry {
    /**
     * php-src's {required, maximum} argument counts of an internal function ("name") or method ("Class::name"),
     * or null for one the reference PHP doesn't have: its calls aren't checked. The shared table
     * ({@link BuiltinMetadata}, arity.txt made by tools/builtin-arity.php) that B1's registry reads too.
     */
    public static int[] arity(String name) {
        return BuiltinMetadata.arity(name);
    }

    /** The name php-src's messages give a function or method: "Class::name" of the class declaring it. */
    public static String declaredName(String name) {
        return BuiltinMetadata.declaredName(name);
    }

    private final PhpLanguage language;
    private final List<PhpFunction> functions = new ArrayList<>();

    Registry(PhpLanguage language) {
        this.language = language;
    }

    List<PhpFunction> functions() {
        return functions;
    }

    /** A built-in function with by-value parameters. */
    public void fn(String name, Builtin body) {
        fn(name, "", body);
    }

    /** A built-in function that needs the calling context (its output, declarations or per-context state). */
    public void fn(String name, ContextBuiltin body) {
        fn(name, "", body);
    }

    /**
     * A built-in function. refMask marks by-reference parameters by position ('1' = by reference, '2' = by
     * reference if a variable is passed: ZEND_SEND_PREFER_REF), and a trailing '*' makes all further parameters by
     * reference (prefer-ref after a '2').
     */
    public void fn(String name, String refMask, Builtin body) {
        functions.add(make(name, name, refMask, body, false, false));
    }

    public void fn(String name, String refMask, ContextBuiltin body) {
        fn(name, refMask, (Builtin) arguments -> body.call(PhpContext.get(null), arguments));
    }

    /**
     * A built-in function whose by-reference mask and argument counts come from php-src's arginfo (params.txt,
     * {@link BuiltinMetadata#signature}), for the extensions arity.txt predates (ext/zlib, ext/openssl): their
     * calls are checked as zend_parse_parameters checks them.
     */
    public void fnArginfo(String name, ContextBuiltin body) {
        BuiltinMetadata.Signature signature = BuiltinMetadata.signature(Str.lower(name));
        if (signature == null) {
            throw new IllegalStateException("no arginfo for " + name);
        }
        int[] arity = arity(name);
        int min = arity != null ? arity[0] : signature.required();
        int max = arity != null ? arity[1] : signature.max();
        functions.add(make(name, name, signature.refMask(),
                (Builtin) arguments -> body.call(PhpContext.get(null), arguments), false, false, min, max));
    }

    /**
     * php-src's ZEND_FALIAS: a function under another name running target's body (registered before), with the
     * alias's own arginfo (params.txt). A message the target's body spells with its own name keeps that name.
     */
    public void alias(String alias, String target) {
        String key = Str.lower(target);
        Builtin body = null;
        for (PhpFunction function : functions) {
            if (function.getBuiltin() != null && key.equals(Str.lower(function.getName()))) {
                body = function.getBuiltin();
            }
        }
        BuiltinMetadata.Signature signature = BuiltinMetadata.signature(Str.lower(alias));
        if (body == null || signature == null) {
            throw new IllegalStateException("no function " + target + " or no arginfo for " + alias);
        }
        int[] arity = arity(alias);
        functions.add(make(alias, alias, signature.refMask(), body, false, false,
                arity != null ? arity[0] : signature.required(), arity != null ? arity[1] : signature.max()));
    }

    /** A built-in method, declared by className in php-src, for built-in classes to add in each context. */
    public PhpFunction method(String className, String name, boolean isStatic, Builtin body) {
        return make(className + "::" + name, name, "", body, isStatic, true);
    }

    private PhpFunction make(String key, String name, String refMask, Builtin body, boolean isStatic, boolean method) {
        int[] arity = arity(key);
        return make(key, name, refMask, body, isStatic, method, arity == null ? 0 : arity[0],
                arity == null ? Integer.MAX_VALUE : arity[1]);
    }

    private PhpFunction make(String key, String name, String refMask, Builtin body, boolean isStatic, boolean method,
                             int min, int max) {
        boolean variadicRef = refMask.endsWith("*");
        String mask = variadicRef ? refMask.substring(0, refMask.length() - 1) : refMask;
        int count = mask.length() + (variadicRef ? 1 : 0);
        PhpFunction.Param[] params = new PhpFunction.Param[count];
        for (int i = 0; i < mask.length(); i++) {
            params[i] = new PhpFunction.Param("arg" + i, mask.charAt(i) != '0', false, Boolean.TRUE, null, true,
                    null);
        }
        if (variadicRef) {
            params[count - 1] = new PhpFunction.Param("rest", true, true, Boolean.TRUE, null, true, null);
        }
        PhpFunction function = new PhpFunction(name, params, false, isStatic, true, false,
                () -> new BuiltinRootNode(language, name, body, method, min, max).getCallTarget());
        function.setBuiltin(body);
        function.setBuiltinKey(Str.lower(key));
        // the holes a call by name leaves take the arginfo defaults (zend_handle_undef_args), made on first need
        function.setDefaults(() -> {
            BuiltinSignature signature = BuiltinSignature.of(Str.lower(key));
            return signature == null ? null
                    : new BuiltinDefaultsRootNode(language, function, signature).getCallTarget();
        });
        if (mask.indexOf('2') >= 0) {
            function.setPreferRef();
        }
        return function;
    }

    /** A built-in body that receives the calling context; Registry looks it up at each call. */
    @FunctionalInterface
    public interface ContextBuiltin {
        Object call(PhpContext context, Object[] arguments);
    }
}
