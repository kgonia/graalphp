package pl.codeloom.php.launcher;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** W5-8a: HttpMain turns the JDK server's TCP_NODELAY on unless the command line set it (as B1HttpMain). */
class HttpMainNoDelayTest {
    @Test
    void noDelayDefaultsToTrueAndKeepsAnExplicitValue() {
        String saved = System.getProperty(HttpMain.NODELAY);
        try {
            System.clearProperty(HttpMain.NODELAY);
            HttpMain.defaultNoDelay();
            assertEquals("true", System.getProperty(HttpMain.NODELAY));
            System.setProperty(HttpMain.NODELAY, "false");
            HttpMain.defaultNoDelay();
            assertEquals("false", System.getProperty(HttpMain.NODELAY));
            assertEquals("sun.net.httpserver.nodelay", HttpMain.NODELAY);
        } finally {
            if (saved == null) {
                System.clearProperty(HttpMain.NODELAY);
            } else {
                System.setProperty(HttpMain.NODELAY, saved);
            }
        }
    }
}
