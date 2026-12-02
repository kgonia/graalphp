package pl.codeloom.php.core;

import java.lang.foreign.MemorySegment;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static pl.codeloom.php.core.CurlConstants.value;

/**
 * ext/curl's share handles (share.c): a CurlShareHandle object carries a {@link Share} (php_curlsh); a persistent
 * one (CurlSharePersistentHandle) is its host's, kept across requests.
 */
public final class CurlShare {
    private CurlShare() {
    }

    private static final long SHOPT_SHARE = value("CURLSHOPT_SHARE");
    private static final long SHOPT_UNSHARE = value("CURLSHOPT_UNSHARE");

    /** The native part of a CurlShareHandle. */
    static final class ShareNative extends CurlState.Native {
        MemorySegment share;

        ShareNative(MemorySegment share) {
            this.share = share;
        }

        @Override
        int order() {
            return 2;
        }

        @Override
        void free(CurlState state) {
            if (!tryCleanup()) {
                state.deferShare(this);
            }
        }

        /** curl_share_cleanup; false while easy handles still use the share (CURLSHE_IN_USE), to retry. */
        boolean tryCleanup() {
            if (share == null) {
                return true;
            }
            if (CurlNative.shareCleanup(share) != CurlNative.CURLSHE_OK) {
                return false;
            }
            share = null;
            return true;
        }
    }

    /** php_curlsh: a share handle's state; a persistent one has no native part of the request's. */
    public static final class Share implements AutoCloseable {
        final MemorySegment share;
        final CurlState state;
        final ShareNative nat;
        int errNo;

        Share(MemorySegment share, CurlState state, ShareNative nat) {
            this.share = share;
            this.state = state;
            this.nat = nat;
        }

        /** curl_share_free_obj: curl_share_cleanup (a persistent handle's stays its host's). */
        @Override
        public void close() {
            if (nat != null) {
                state.free(nat);
            }
        }
    }

    /** Z_PARAM_OBJECT_OF_CLASS(share_handle, curl_share_ce). */
    public static Share share(PhpHost host, Object value, String function, int position) {
        if (host.internal(value) instanceof Share sh && sh.nat != null) {
            return sh;
        }
        throw CoreArgs.typeError(host, function, position, "share_handle", "CurlShareHandle", value);
    }

    /** curl_share_init: a CurlShareHandle (owned). */
    public static Object init(PhpHost host) {
        CurlState state = CurlCore.state(host);
        MemorySegment handle = CurlNative.shareInit();
        ShareNative nat = new ShareNative(handle);
        Share sh = new Share(handle, state, nat);
        Object object = host.newInternalObject("CurlShareHandle", sh);
        state.track(nat);
        host.curlTrack(sh, () -> state.queue(nat));
        return object;
    }

    /** curl_share_setopt. */
    public static boolean setopt(PhpHost host, Share sh, long option, Object value) {
        CurlCore.state(host);
        int error;
        if (option == SHOPT_SHARE || option == SHOPT_UNSHARE) {
            error = CurlNative.shareSetoptLong(sh.share, (int) option, host.toLong(value));
        } else {
            sh.errNo = CurlNative.CURLSHE_BAD_OPTION;
            throw host.error("ValueError", "curl_share_setopt(): Argument #2 ($option) is not a valid cURL share "
                    + "option");
        }
        sh.errNo = error;
        return error == CurlNative.CURLSHE_OK;
    }

    /** curl_share_errno. */
    public static long errno(Share sh) {
        return sh.errNo;
    }

    /**
     * curl_share_init_persistent: a CurlSharePersistentHandle (owned) over the handle persisted for the set of
     * options (made and kept in persisted, the host's CURL_G(persistent_curlsh), when it has none).
     */
    public static Object initPersistent(PhpHost host, Object options, Map<Long, MemorySegment> persisted) {
        CurlCore.state(host);
        if (host.size(options) == 0) {
            throw host.error("ValueError", "curl_share_init_persistent(): Argument #1 ($share_options) must not be "
                    + "empty");
        }
        long dns = value("CURL_LOCK_DATA_DNS");
        long ssl = value("CURL_LOCK_DATA_SSL_SESSION");
        long connect = value("CURL_LOCK_DATA_CONNECT");
        long psl = value("CURL_LOCK_DATA_PSL");
        long persistentId = 0;
        for (int p = host.first(options); p >= 0; p = host.next(options, p)) {
            Object entry = host.valueAt(options, p);
            Long option = tryGetLong(host, entry);
            if (option == null) {
                throw host.error("TypeError", "curl_share_init_persistent(): Argument #1 ($share_options) must "
                        + "contain only int values, " + CoreArgs.valueName(host, entry) + " given");
            }
            if (option == value("CURL_LOCK_DATA_COOKIE")) {
                throw host.error("ValueError", "curl_share_init_persistent(): Argument #1 ($share_options) must "
                        + "not contain CURL_LOCK_DATA_COOKIE because sharing cookies across PHP requests is unsafe");
            } else if (option == dns) {
                persistentId |= 1;
            } else if (option == ssl) {
                persistentId |= 1 << 1;
            } else if (option == connect) {
                persistentId |= 1 << 2;
            } else if (option == psl) {
                persistentId |= 1 << 3;
            } else {
                throw host.error("ValueError", "curl_share_init_persistent(): Argument #1 ($share_options) must "
                        + "contain only CURL_LOCK_DATA_* constants");
            }
        }
        long[] order = {dns, ssl, connect, psl};
        Object shareOptions = host.newArray(4);
        for (int bit = 0; bit < 4; bit++) {
            if ((persistentId & (1L << bit)) != 0) {
                host.appendOwned(shareOptions, order[bit]);
            }
        }
        MemorySegment handle = persisted.get(persistentId);
        if (handle == null) {
            handle = CurlNative.shareInit();
            for (int p = host.first(shareOptions); p >= 0; p = host.next(shareOptions, p)) {
                int error = CurlNative.shareSetoptLong(handle, CurlNative.SHOPT_SHARE,
                        (Long) host.valueAt(shareOptions, p));
                if (error != CurlNative.CURLSHE_OK) {
                    CurlNative.shareCleanup(handle);
                    host.release(shareOptions);
                    throw host.error("Exception", "Could not construct persistent cURL share handle: "
                            + new String(CurlNative.shareStrerror(error), StandardCharsets.UTF_8));
                }
            }
            persisted.put(persistentId, handle);
        }
        Object object = host.newInternalObject("CurlSharePersistentHandle", new Share(handle, null, null));
        host.setPropertyOwned(object, host.string("options".getBytes(StandardCharsets.US_ASCII)), shareOptions);
        return object;
    }

    /** zval_try_get_long: an int from a scalar (a leading-numeric string warns), or null when it has none. */
    private static Long tryGetLong(PhpHost host, Object value) {
        if (value instanceof Long l) {
            return l;
        }
        if (host.isNull(value)) {
            return 0L;
        }
        if (value instanceof Boolean b) {
            return b ? 1L : 0L;
        }
        if (value instanceof Double d) {
            if (!(d >= -9.223372036854775808E18 && d < 9.223372036854775807E18)) {
                return null;
            }
            long l = (long) (double) d;
            if (l != d) {
                host.deprecated("Implicit conversion from float " + pl.codeloom.php.ir.PhpFloatFormat.doubleToRepr(d)
                        + " to int loses precision");
            }
            return l;
        }
        if (host.isString(value)) {
            byte[] bytes = host.bytes(value);
            Number number = pl.codeloom.php.ir.PhpNumericString.parse(bytes, false);
            if (number == null) {
                number = pl.codeloom.php.ir.PhpNumericString.parse(bytes, true);
                if (number == null) {
                    return null;
                }
                host.warning("A non-numeric value encountered");
            }
            return number instanceof Long l ? l : doubleToLong(number.doubleValue());
        }
        return null;
    }

    /** zend_dval_to_lval: out of range wraps modularly. */
    private static long doubleToLong(double d) {
        return d >= -0x1p63 && d < 0x1p63 ? (long) d : pl.codeloom.php.ir.PhpFloatFormat.wrapToLong(d);
    }
}
