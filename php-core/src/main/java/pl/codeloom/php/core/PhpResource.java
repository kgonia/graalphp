package pl.codeloom.php.core;

/**
 * A PHP resource: a stream, a directory handle or a stream context. The handle is the built-in's own state; type is
 * what get_resource_type() reports ("stream"), and a closed resource reports "Unknown". A host that counts its
 * values (B1) counts a resource's references here, as php-src's zend_resource refcount: the last one going frees
 * it ({@link StreamCore#freeResource}); Truffle PHP's collector frees resources instead and leaves the count alone.
 */
public final class PhpResource extends CountedValue {
    private final int id;
    private final String type;
    private Object handle;
    /** The references a counting host holds: one, its owner's, when made. */
    private int references = 1;

    public PhpResource(int id, String type, Object handle) {
        this.id = id;
        this.type = type;
        this.handle = handle;
    }

    public int getId() {
        return id;
    }

    public String getType() {
        return handle == null ? "Unknown" : type;
    }

    public Object getHandle() {
        return handle;
    }

    public boolean isClosed() {
        return handle == null;
    }

    public void close() {
        handle = null;
    }

    /** A counting host's new reference. */
    public void retain() {
        references++;
    }

    /** A counting host gives a reference up: true when it was the last. */
    public boolean drop() {
        if (--references < 0) {
            throw new IllegalStateException("negative resource refcount");
        }
        return references == 0;
    }
}
