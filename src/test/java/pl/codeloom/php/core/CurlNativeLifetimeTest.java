package pl.codeloom.php.core;

import org.junit.jupiter.api.Test;
import pl.codeloom.php.b1.B1Compiler;
import pl.codeloom.php.b1.runtime.B1Object;
import pl.codeloom.php.b1.runtime.B1RequestContext;
import pl.codeloom.php.ir.PhpIrLowerer;

import java.io.ByteArrayOutputStream;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * W3-3b Slice 3: what ext/curl's handles own natively, and the values a callback hands back, live exactly as long
 * as php-src keeps them (interface.c, multi.c). Driven through B1's host, below what a script can reach: libcurl's
 * pointers (CURLOPT_STDERR's FILE*, the slists and mime structures) and libcurl's callbacks called directly.
 */
class CurlNativeLifetimeTest {
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final B1RequestContext ctx = new B1RequestContext(out);
    private final PhpHost host = ctx.coreHost();

    private void run(String name, String source) {
        var unit = PhpIrLowerer.lowerB1File(name, source.getBytes(StandardCharsets.UTF_8), f -> false, c -> false);
        B1Object.release(ctx, B1Compiler.compileB1(unit, ctx, 7500).entry().invoke0(ctx, null));
    }

    private String output() {
        return out.toString(StandardCharsets.UTF_8);
    }

    private void finish() {
        ctx.shutdown();
        assertEquals(0, ctx.liveDestructibleCount());
        assertFalse(ctx.builtinState().core().holdsHandles());
    }

    /** A FILE* stand-in libcurl only stores (no verbose transfer writes to it), counting its closes. */
    private static final class Stdio implements CurlStream.Stdio {
        private final MemorySegment fp = Arena.global().allocate(64);
        int closed;

        @Override
        public MemorySegment fp() {
            return fp;
        }

        @Override
        public void close() {
            closed++;
        }
    }

    /** A writable stream whose FILE* is a {@link Stdio}. */
    private record Stream(Stdio stdio) implements CurlStream {
        @Override public long write(byte[] bytes) { return bytes.length; }
        @Override public byte[] read(int max) { return new byte[0]; }
        @Override public int seek(long offset, int whence) { return -1; }
        @Override public boolean writable() { return true; }
        @Override public boolean directory() { return false; }
        @Override public long size() { return -1; }
        @Override public void close() { }
    }

    /**
     * P0-1: curl_easy_duphandle copies CURLOPT_STDERR's FILE* into the copy (and libcurl into a pushed stream's
     * handle): it stays open while any handle has it, as php-src's stream does while any copy counts it.
     */
    @Test
    void stderrFileOutlivesTheHandleItWasSetOn() {
        assumeTrue(CurlNative.available(), "libcurl");
        Stdio stdio = new Stdio();
        ctx.setGlobal("err", host.newResource("stream", new Stream(stdio)));
        run("stderr.php", """
                <?php
                $ch = curl_init();
                var_dump(curl_setopt($ch, CURLOPT_STDERR, $err));
                $copy = curl_copy_handle($ch);
                $clone = curl_copy_handle($copy);
                unset($ch);
                """);
        assertEquals(0, stdio.closed, "the copies still have the FILE*");
        run("copy.php", "<?php\nunset($copy);\n");
        assertEquals(0, stdio.closed, "the clone still has the FILE*");
        run("clone.php", "<?php\nunset($clone);\n");
        assertEquals(1, stdio.closed, "closed once, with the last handle");
        run("reset.php", """
                <?php
                $ch = curl_init();
                curl_setopt($ch, CURLOPT_STDERR, $err);
                $copy = curl_copy_handle($ch);
                curl_setopt($ch, CURLOPT_STDERR, null);
                curl_reset($copy);
                """);
        assertEquals(2, stdio.closed, "the last of the two handles that let it go closed it");
        run("end.php", "<?php\nunset($ch, $copy, $err);\n");
        assertEquals("bool(true)\n", output());
        finish();
    }

    private CurlMulti.Multi multi(String variable) {
        return (CurlMulti.Multi) host.internal(ctx.globalValue(variable));
    }

    private CurlCore.Easy easy(String variable) {
        return (CurlCore.Easy) host.internal(ctx.globalValue(variable));
    }

    /**
     * P0-2: _php_server_push_callback. A push callable that replaces CURLMOPT_PUSHFUNCTION while it runs keeps its
     * closure (and what it uses) until it returns; a result whose conversion throws (its warning's output handler)
     * leaves the exception pending and denies the push with php-src's 1: the object lets go of the handle libcurl
     * frees, so it is never freed twice (and the throw no longer escapes the callback).
     */
    @Test
    void serverPushHoldsItsCallableAndOwnsThePushedHandle() {
        assumeTrue(CurlNative.available(), "libcurl");
        run("push.php", """
                <?php
                class D {
                    public $name;
                    public function __construct($name) { $this->name = $name; }
                    public function __destruct() { echo "[{$this->name} destructed]\\n"; }
                }
                class Pushed {}
                $mh = curl_multi_init();
                $parent = curl_init();
                curl_multi_add_handle($mh, $parent);
                $guard = new D('closure use');
                curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, function ($parent, $pushed, $headers) use ($guard) {
                    global $mh;
                    curl_multi_setopt($mh, CURLMOPT_PUSHFUNCTION, function ($parent, $pushed, $headers) {
                        return new Pushed();
                    });
                    echo "replaced\\n";
                    return CURL_PUSH_DENY;
                });
                unset($guard);
                """);
        CurlMulti.Multi mh = multi("mh");
        CurlCore.Easy parent = easy("parent");
        MemorySegment denied = CurlNative.easyInit();
        assertEquals(1, CurlMulti.serverPush(mh, parent.cp(), denied, 0, MemorySegment.NULL), "CURL_PUSH_DENY");
        assertEquals("replaced\n[closure use destructed]\n", output(), "the closure lived through its call");
        assertEquals(1, mh.easyh.size());
        CurlNative.easyCleanup(denied); // libcurl's part: the denied handle is its own to free, not the object's

        run("throwing.php", """
                <?php
                ob_start(function ($buffer) {
                    if (str_contains($buffer, 'could not be converted')) {
                        throw new Exception('output handler');
                    }
                    return $buffer;
                }, 1);
                """);
        // php_curl_get_long of an object is 1, CURL_PUSH_DENY: denied, the conversion's throw kept
        MemorySegment pushed = CurlNative.easyInit();
        assertEquals(1, CurlMulti.serverPush(mh, parent.cp(), pushed, 0, MemorySegment.NULL), "CURL_PUSH_DENY");
        assertEquals(1, mh.easyh.size());
        CurlNative.easyCleanup(pushed); // libcurl's part: the object let go of it
        Throwable pending = mh.state.takePending();
        assertNotNull(pending, "the conversion's exception waits for the curl function");
        assertNull(host.cleared(pending));
        run("end.php", "<?php\nob_end_clean();\nunset($mh, $parent);\n");
        finish();
    }

    /**
     * P0-3: a list or mime structure replaced from a callback, while libcurl runs the transfer that may still read
     * the old one, is freed with the handle; outside a transfer it goes once libcurl points at the new one.
     */
    @Test
    void structuresReplacedDuringATransferWaitForTheHandle() {
        assumeTrue(CurlNative.available(), "libcurl");
        run("lists.php", """
                <?php
                $ch = curl_init();
                curl_setopt($ch, CURLOPT_HTTPHEADER, ['X-One: 1']);
                curl_setopt($ch, CURLOPT_HTTPHEADER, ['X-Two: 2']);
                curl_setopt($ch, CURLOPT_POSTFIELDS, ['a' => 'b']);
                curl_setopt($ch, CURLOPT_POSTFIELDS, ['c' => 'd']);
                """);
        CurlCore.Easy ch = easy("ch");
        assertEquals(1, ch.nat.toFree.slist.size(), "the replaced list was freed");
        assertEquals(1, ch.nat.toFree.post.size(), "the replaced structure was freed");
        ch.state.enter(); // as inside curl_exec
        try {
            run("callback.php", """
                    <?php
                    curl_setopt($ch, CURLOPT_HTTPHEADER, ['X-Three: 3']);
                    curl_setopt($ch, CURLOPT_POSTFIELDS, ['e' => 'f']);
                    """);
            assertEquals(2, ch.nat.toFree.slist.size(), "the list a running transfer may read is kept");
            assertEquals(2, ch.nat.toFree.post.size(), "the structure a running transfer may read is kept");
        } finally {
            ch.state.leave();
        }
        run("end.php", "<?php\nunset($ch);\n");
        finish();
    }

    /**
     * P0-5: a callback's result is given up whatever the code after the call throws (here the warning of a stream
     * gone, whose output handler throws): the exception waits for the curl function and the callback's count is
     * still returned, as php-src goes on with EG(exception) set.
     */
    @Test
    void callbackResultIsGivenUpWhenVerifyingHandlersThrows() {
        assumeTrue(CurlNative.available(), "libcurl");
        run("write.php", """
                <?php
                class D {
                    public $name;
                    public function __construct($name) { $this->name = $name; }
                    public function __destruct() { echo "[{$this->name} destructed]"; }
                }
                $header = fopen('php://memory', 'w+');
                $ch = curl_init();
                curl_setopt($ch, CURLOPT_WRITEHEADER, $header);
                curl_setopt($ch, CURLOPT_WRITEFUNCTION, function ($ch, $data) {
                    global $header;
                    fclose($header);
                    return new D('result');
                });
                ob_start(function ($buffer) {
                    if (str_contains($buffer, 'gone away')) {
                        throw new Exception('output handler');
                    }
                    return $buffer;
                }, 1);
                """);
        CurlCore.Easy ch = easy("ch");
        try (Arena arena = Arena.ofConfined()) {
            MemorySegment data = arena.allocateFrom(ValueLayout.JAVA_BYTE, "abc".getBytes(StandardCharsets.US_ASCII));
            ch.state.enter();
            long written;
            try {
                written = CurlUpcalls.write(ch.state, data, 1, 3, ch.userdata());
            } finally {
                ch.state.leave();
            }
            assertEquals(1, written, "the result converted as php_curl_get_long does (an object is 1)");
        }
        run("after.php", "<?php\nob_end_clean();\necho \"|after\";\n");
        assertTrue(output().endsWith("[result destructed]|after"), output());
        Throwable pending = ch.state.takePending();
        assertNotNull(pending);
        assertNull(host.cleared(pending));
        run("end.php", "<?php\nunset($ch, $header);\n");
        finish();
    }
}
