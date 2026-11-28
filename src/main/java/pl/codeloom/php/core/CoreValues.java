package pl.codeloom.php.core;

/** Sentinels shared by the core and its hosts. */
public final class CoreValues {
    private CoreValues() {
    }

    /** An absent array element or argument (a present one can hold null). */
    public static final Object MISSING = new Object() {
        @Override
        public String toString() {
            return "MISSING";
        }
    };
}
