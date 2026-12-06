package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.SerializeCore;

/**
 * An object of __PHP_Incomplete_Class (ext/standard/incomplete_class.c): what unserialize() makes of a class it
 * can't find. It has the properties it was read with, __PHP_Incomplete_Class_Name first; var_dump, var_export,
 * foreach and serialize() see them, but PHP code that reaches one through the object meets php-src's incomplete
 * handlers: a write, an unset and a method call (__construct() too: its class definition has no methods) throw its
 * Error, property_exists() warns and is false; a read or an isset, which php-src answers with a warning and null,
 * B1 declines.
 */
final class B1IncompleteObject extends B1Object {
    B1IncompleteObject(B1RequestContext ctx, long id, String type, B1RequestContext.ClassDef definition) {
        super(ctx, id, type, definition);
        constructing = false;
    }

    /** incomplete_class.c's INCOMPLETE_CLASS_MSG for what the script tried. */
    private B1Thrown refused(B1RequestContext ctx, String what) {
        return ctx.error("Error", message(what));
    }

    private String message(String what) {
        Object name = read(SerializeCore.MAGIC_MEMBER);
        // php_lookup_class_name: the name the object was read with
        String className = name instanceof B1Bytes || name instanceof String ? name.toString() : "unknown";
        int nul = className.indexOf('\0');
        return "The script tried to " + what + " on an incomplete object. Please ensure that the class definition \""
                + (nul < 0 ? className : className.substring(0, nul)) + "\" of the object you are trying to operate "
                + "on was loaded _before_ unserialize() gets called or provide an autoloader to load the class "
                + "definition";
    }

    /**
     * property_exists() of an incomplete object: the has_property handler's warning ("access a property"), and
     * false whatever the object holds.
     */
    boolean exists(B1RequestContext ctx) {
        ctx.coreHost().warning("property_exists(): " + message("access a property"));
        return false;
    }

    @Override boolean has(String name) {
        throw new B1RequestContext.Unsupported("B1 runtime does not implement reading a property of an incomplete object");
    }
    @Override Object readSlow(B1RequestContext ctx, String name, boolean quiet) {
        throw new B1RequestContext.Unsupported("B1 runtime does not implement reading a property of an incomplete object");
    }
    @Override boolean hasProperty(B1RequestContext ctx, String name, boolean empty) {
        throw new B1RequestContext.Unsupported("B1 runtime does not implement reading a property of an incomplete object");
    }
    @Override void writeSlow(B1RequestContext ctx, String name, B1Bytes key, Object value) { throw refused(ctx, "modify a property"); }
    @Override B1Ref placeOrNull(B1RequestContext ctx, String name, boolean rw) { throw refused(ctx, "modify a property"); }
    @Override public void unsetProperty(B1RequestContext ctx, String name) { throw refused(ctx, "modify a property"); }
    @Override public void write(B1RequestContext ctx, String name, Object value) { throw refused(ctx, "modify a property"); }
    @Override public void writeNamed(B1RequestContext ctx, Object nameValue, Object value) { throw refused(ctx, "modify a property"); }
    @Override public B1Ref property(B1RequestContext ctx, String name) { throw refused(ctx, "modify a property"); }
    @Override public B1Ref existingProperty(B1RequestContext ctx, String name) { throw refused(ctx, "modify a property"); }
    @Override B1Thrown undefinedMethod(B1RequestContext ctx, String name) { return refused(ctx, "call a method"); }
}
