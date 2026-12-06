package pl.codeloom.php.b1.api;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Objects;

/**
 * What one piece of PHP code a {@link PhpContext} ran left: its exit status, the output it sent (stdout), what it logged
 * (stderr: log_errors' lines, such as an uncaught fatal error's), how long it took, and whether the engine's request
 * timeout stopped waiting for it. Immutable: the output bytes are copied in and out.
 *
 * @param exitStatus  exit()'s status, 255 after an uncaught exception or a fatal error, 0 otherwise; 255 when timed out
 * @param stdoutBytes the output, as PHP wrote it (bytes, not necessarily UTF-8)
 * @param stderr      the error log lines, each ending in a newline
 * @param elapsed     the wall-clock time of the call
 * @param timedOut    whether the engine's request timeout ran out (the context is then unusable but for close)
 */
public record PhpResult(int exitStatus, byte[] stdoutBytes, String stderr, Duration elapsed, boolean timedOut) {
    public PhpResult {
        stdoutBytes = stdoutBytes.clone();
        Objects.requireNonNull(stderr, "stderr");
        Objects.requireNonNull(elapsed, "elapsed");
    }

    /** The output bytes (a copy). */
    @Override public byte[] stdoutBytes() { return stdoutBytes.clone(); }

    /** The output decoded as UTF-8 (a malformed sequence becomes U+FFFD). */
    public String stdout() { return new String(stdoutBytes, StandardCharsets.UTF_8); }

    /** Whether the code ended normally: status 0 and no timeout. */
    public boolean succeeded() { return exitStatus == 0 && !timedOut; }

    @Override public boolean equals(Object other) {
        return other instanceof PhpResult that && exitStatus == that.exitStatus && timedOut == that.timedOut
                && Arrays.equals(stdoutBytes, that.stdoutBytes) && stderr.equals(that.stderr) && elapsed.equals(that.elapsed);
    }

    @Override public int hashCode() {
        return Objects.hash(exitStatus, Arrays.hashCode(stdoutBytes), stderr, elapsed, timedOut);
    }

    @Override public String toString() {
        return "PhpResult[exitStatus=" + exitStatus + ", stdout=" + stdoutBytes.length + " bytes, stderr="
                + stderr.length() + " chars, elapsed=" + elapsed + (timedOut ? ", timedOut" : "") + "]";
    }
}
