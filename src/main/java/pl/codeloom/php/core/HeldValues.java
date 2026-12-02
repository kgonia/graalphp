package pl.codeloom.php.core;

import java.util.function.Consumer;

/**
 * An internal object's state that keeps PHP values counted, as php-src's get_gc handler reports them (a CurlHandle's
 * callbacks, private data and post fields, a CurlMultiHandle's easy handles): a host's cycle collector visits them as
 * edges of the object that carries the state.
 */
public interface HeldValues {
    /** Visits each value the state holds one count of. */
    void heldValues(Consumer<Object> visit);
}
