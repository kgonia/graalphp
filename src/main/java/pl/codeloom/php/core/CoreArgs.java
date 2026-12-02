package pl.codeloom.php.core;

import pl.codeloom.php.ir.PhpFloatFormat;
import pl.codeloom.php.ir.PhpNumericString;

import java.nio.charset.StandardCharsets;

/**
 * zend_parse_parameters' rules for the shared core's builtins (Zend/zend_API.c): the weak mode's coercions
 * (zend_parse_arg_*_weak), strict_types' TypeErrors, the null deprecation and php-src's messages. Positions are
 * 1-based as in the messages; {@code function} is the name the messages give.
 */
public final class CoreArgs {
    private CoreArgs() {
    }

    // ------------------------------------------------------------------ messages

    /** zend_zval_value_name: what a type error says was given ("true"/"false" for booleans, a class name). */
    public static String valueName(PhpHost host, Object value) {
        if (value instanceof Boolean flag) {
            return flag ? "true" : "false";
        }
        return typeName(host, value);
    }

    /** zend_zval_type_name: null, bool, int, float, string, array, or the class name of an object. */
    public static String typeName(PhpHost host, Object value) {
        if (value == null || host.isNull(value)) {
            return "null";
        }
        if (value instanceof Boolean) {
            return "bool";
        }
        if (value instanceof Long) {
            return "int";
        }
        if (value instanceof Double) {
            return "float";
        }
        if (host.isString(value)) {
            return "string";
        }
        if (host.isArray(value)) {
            return "array";
        }
        if (host.isObject(value)) {
            return host.className(value);
        }
        return "resource";
    }

    /** "f(): Argument #i ($name) must be of type T, U given". */
    public static RuntimeException typeError(PhpHost host, String function, int index, String name, String type,
                                             Object given) {
        return host.error("TypeError", function + "(): Argument #" + index + " ($" + name + ") must be of type "
                + type + ", " + valueName(host, given) + " given");
    }

    /** "f(): Argument #i ($name) " + rest, as a ValueError. */
    public static RuntimeException valueError(PhpHost host, String function, int index, String name, String rest) {
        return host.error("ValueError", function + "(): Argument #" + index + " ($" + name + ") " + rest);
    }

    /** zend_null_arg_deprecated (weak mode): the deprecation of null for a scalar parameter. */
    private static void nullDeprecated(PhpHost host, String function, int index, String name, String type) {
        host.deprecated(function + "(): Passing null to parameter #" + index + " ($" + name + ") of type " + type
                + " is deprecated");
    }

    private static boolean isNull(PhpHost host, Object value) {
        return value == null || host.isNull(value);
    }

    // ------------------------------------------------------------------ string

    /** 's': a string parameter. */
    public static byte[] string(PhpHost host, Object value, String function, int index, String name) {
        if (host.isString(value)) {
            return host.bytes(value);
        }
        return stringSlow(host, value, function, index, name, "string");
    }

    /** 's' with the type the message names (a parameter declared array|string, say). */
    public static byte[] string(PhpHost host, Object value, String function, int index, String name, String type) {
        if (host.isString(value)) {
            return host.bytes(value);
        }
        return stringSlow(host, value, function, index, name, type);
    }

    /** 's!': null stays null. */
    public static byte[] nullableString(PhpHost host, Object value, String function, int index, String name) {
        if (isNull(host, value)) {
            return null;
        }
        return string(host, value, function, index, name, "?string");
    }

    private static byte[] stringSlow(PhpHost host, Object value, String function, int index, String name,
                                     String type) {
        // zend_parse_arg_str_slow: strict_types takes strings only
        if (host.strictTypes()) {
            throw typeError(host, function, index, name, type, value);
        }
        if (host.isObject(value)) {
            if (host.hasToString(value)) {
                // OBJ_RELEASE: the frame keeps the string and lets the object go
                byte[] converted = host.toBytes(value);
                host.argumentConverted(value, function, index);
                return converted;
            }
            throw typeError(host, function, index, name, type, value);
        }
        if (isNull(host, value)) {
            nullDeprecated(host, function, index, name, type);
            return new byte[0];
        }
        if (value instanceof Long n) {
            return Long.toString(n).getBytes(StandardCharsets.US_ASCII);
        }
        if (value instanceof Double d) {
            return PhpFloatFormat.formatDouble(d, 14).getBytes(StandardCharsets.US_ASCII);
        }
        if (value instanceof Boolean flag) {
            return flag ? new byte[] {'1'} : new byte[0];
        }
        throw typeError(host, function, index, name, type, value);
    }

    // ------------------------------------------------------------------ int

    /** 'l': an int parameter. */
    public static long integer(PhpHost host, Object value, String function, int index, String name) {
        if (value instanceof Long n) {
            return n;
        }
        return integerSlow(host, value, function, index, name, "int");
    }

    /** 'l' with the type the message names (?int for a nullable one). */
    public static long integer(PhpHost host, Object value, String function, int index, String name, String type) {
        if (value instanceof Long n) {
            return n;
        }
        return integerSlow(host, value, function, index, name, type);
    }

    private static long integerSlow(PhpHost host, Object value, String function, int index, String name,
                                    String type) {
        if (host.strictTypes()) {
            throw typeError(host, function, index, name, type, value);
        }
        if (value instanceof Double d) {
            return floatToInteger(host, d, null, function, index, name, type, value);
        }
        if (host.isString(value)) {
            byte[] bytes = host.bytes(value);
            Number n = numeric(host, bytes);
            if (n == null) {
                throw typeError(host, function, index, name, type, value);
            }
            if (n instanceof Long l) {
                return l;
            }
            return floatToInteger(host, n.doubleValue(), bytes, function, index, name, type, value);
        }
        if (isNull(host, value)) {
            nullDeprecated(host, function, index, name, type);
            return 0;
        }
        if (value instanceof Boolean flag) {
            return flag ? 1 : 0;
        }
        throw typeError(host, function, index, name, type, value);
    }

    /** ZEND_DOUBLE_FITS_LONG, zend_dval_to_lval and zend_is_long_compatible's deprecation. */
    private static long floatToInteger(PhpHost host, double d, byte[] string, String function, int index,
                                       String name, String type, Object value) {
        if (Double.isNaN(d) || !(d >= -0x1p63 && d < 0x1p63)) {
            throw typeError(host, function, index, name, type, value);
        }
        long l = (long) d;
        if ((double) l != d) {
            host.deprecated(string == null
                    ? "Implicit conversion from float " + PhpFloatFormat.doubleToRepr(d) + " to int loses precision"
                    : "Implicit conversion from float-string \"" + new String(string, StandardCharsets.UTF_8)
                    + "\" to int loses precision");
        }
        return l;
    }

    /**
     * is_numeric_str_function: a numeric string's value, or a leading-numeric one's after "A non-numeric value
     * encountered"; null for a string that is not numeric.
     */
    private static Number numeric(PhpHost host, byte[] bytes) {
        Number n = PhpNumericString.parse(bytes, false);
        if (n != null) {
            return n;
        }
        n = PhpNumericString.parse(bytes, true);
        if (n != null) {
            host.warning("A non-numeric value encountered");
        }
        return n;
    }

    // ------------------------------------------------------------------ float

    /** 'd': a float parameter. */
    public static double number(PhpHost host, Object value, String function, int index, String name) {
        if (value instanceof Double d) {
            return d;
        }
        if (value instanceof Long n) {
            return n;
        }
        if (host.strictTypes()) {
            throw typeError(host, function, index, name, "float", value);
        }
        if (host.isString(value)) {
            Number n = numeric(host, host.bytes(value));
            if (n == null) {
                throw typeError(host, function, index, name, "float", value);
            }
            return n.doubleValue();
        }
        if (isNull(host, value)) {
            nullDeprecated(host, function, index, name, "float");
            return 0;
        }
        if (value instanceof Boolean flag) {
            return flag ? 1 : 0;
        }
        throw typeError(host, function, index, name, "float", value);
    }

    /** 'n': an int|float parameter: Long or Double. */
    public static Number intOrFloat(PhpHost host, Object value, String function, int index, String name) {
        if (value instanceof Long || value instanceof Double) {
            return (Number) value;
        }
        if (host.strictTypes()) {
            throw typeError(host, function, index, name, "int|float", value);
        }
        if (host.isString(value)) {
            Number n = numeric(host, host.bytes(value));
            if (n == null) {
                throw typeError(host, function, index, name, "int|float", value);
            }
            return n;
        }
        if (isNull(host, value)) {
            nullDeprecated(host, function, index, name, "int|float");
            return 0L;
        }
        if (value instanceof Boolean flag) {
            return flag ? 1L : 0L;
        }
        throw typeError(host, function, index, name, "int|float", value);
    }

    // ------------------------------------------------------------------ bool

    /** 'b': a bool parameter. */
    public static boolean bool(PhpHost host, Object value, String function, int index, String name) {
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (host.strictTypes() || host.isArray(value) || host.isObject(value)) {
            throw typeError(host, function, index, name, "bool", value);
        }
        if (isNull(host, value)) {
            nullDeprecated(host, function, index, name, "bool");
            return false;
        }
        if (value instanceof Long n) {
            return n != 0;
        }
        if (value instanceof Double d) {
            return d != 0;
        }
        if (host.isString(value)) {
            byte[] s = host.bytes(value);
            return !(s.length == 0 || s.length == 1 && s[0] == '0');
        }
        throw typeError(host, function, index, name, "bool", value);
    }

    // ------------------------------------------------------------------ array

    /** 'a': an array parameter. */
    public static Object array(PhpHost host, Object value, String function, int index, String name) {
        if (host.isArray(value)) {
            return value;
        }
        throw typeError(host, function, index, name, "array", value);
    }

    /** 'a!': null stays null. */
    public static Object nullableArray(PhpHost host, Object value, String function, int index, String name) {
        if (isNull(host, value)) {
            return null;
        }
        if (host.isArray(value)) {
            return value;
        }
        throw typeError(host, function, index, name, "?array", value);
    }

    /** Whether a value is PHP's truthy (zend_is_true) for the scalars and arrays the core handles. */
    public static boolean truth(PhpHost host, Object value) {
        if (value instanceof Boolean flag) {
            return flag;
        }
        if (value instanceof Long n) {
            return n != 0;
        }
        if (value instanceof Double d) {
            return d != 0;
        }
        if (isNull(host, value)) {
            return false;
        }
        if (host.isString(value)) {
            byte[] s = host.bytes(value);
            return !(s.length == 0 || s.length == 1 && s[0] == '0');
        }
        if (host.isArray(value)) {
            return host.size(value) != 0;
        }
        return true;
    }
}
