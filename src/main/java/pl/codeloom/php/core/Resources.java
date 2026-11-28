package pl.codeloom.php.core;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

/** The tables generated from php-src (src/main/resources/pl/codeloom/php/core/*.txt, made by tools/*.php). */
public final class Resources {
    private Resources() {
    }

    /** A table's bytes. */
    public static byte[] read(String name) {
        try (InputStream in = Resources.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IllegalStateException("missing resource " + name);
            }
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read resource " + name, e);
        }
    }
}
