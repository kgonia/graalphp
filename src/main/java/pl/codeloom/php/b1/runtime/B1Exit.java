package pl.codeloom.php.b1.runtime;

/**
 * exit()/die() and a fatal error unwinding the script (php-src's unwind_exit): no catch block takes it and no finally
 * block runs, while frames still release their values on the way out. The request then runs its shutdown functions and
 * destructors.
 */
public final class B1Exit extends RuntimeException {
    public final int status;

    public B1Exit(int status) {
        super(null, null, false, false);
        this.status = status;
    }
}
