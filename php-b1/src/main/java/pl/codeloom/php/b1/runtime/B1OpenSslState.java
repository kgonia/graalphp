package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.OpenSslErrors;

import java.security.SecureRandom;

/**
 * ext/openssl's per-request state: OPENSSL_G(errors), the ring of OpenSSL errors openssl_error_string() pops
 * (php-src keeps it per thread for the process; a B1 request starts with it empty), and the random source of
 * openssl_random_pseudo_bytes() (RAND_bytes).
 */
final class B1OpenSslState {
    final OpenSslErrors errors = new OpenSslErrors();
    private SecureRandom random;

    SecureRandom random() {
        if (random == null) {
            random = new SecureRandom();
        }
        return random;
    }

    void reset() {
        errors.clear();
    }
}
