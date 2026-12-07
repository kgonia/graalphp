package pl.codeloom.php.core;

import java.io.ByteArrayOutputStream;

/**
 * ext/standard's escapeshellarg() and escapeshellcmd() (ext/standard/exec.c, the POSIX forms) and the
 * image_type_to_mime_type() / image_type_to_extension() tables (image.c). PHP runs with an UTF-8 LC_CTYPE: a valid
 * multibyte character is copied whole, an invalid or incomplete byte is dropped.
 */
public final class ShellCore {
    private ShellCore() {}

    /** The length of the valid UTF-8 character at {@code at}, or -1 (invalid or incomplete: php_mblen's -1 and -2). */
    private static int mbLength(byte[] s, int at) {
        int b = s[at] & 0xFF;
        if (b < 0x80) return 1;
        int len;
        int min;
        int cp;
        if (b >= 0xC2 && b <= 0xDF) { len = 2; min = 0x80; cp = b & 0x1F; }
        else if (b >= 0xE0 && b <= 0xEF) { len = 3; min = 0x800; cp = b & 0x0F; }
        else if (b >= 0xF0 && b <= 0xF4) { len = 4; min = 0x10000; cp = b & 0x07; }
        else return -1;
        if (at + len > s.length) return -1;
        for (int i = 1; i < len; i++) {
            int c = s[at + i] & 0xFF;
            if ((c & 0xC0) != 0x80) return -1;
            cp = cp << 6 | c & 0x3F;
        }
        if (cp < min || cp > 0x10FFFF || cp >= 0xD800 && cp <= 0xDFFF) return -1;
        return len;
    }

    /** php_escape_shell_arg: the argument in single quotes, each single quote as '\''. */
    public static byte[] escapeArg(byte[] arg) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(arg.length + 2);
        out.write('\'');
        for (int x = 0; x < arg.length; ) {
            int len = mbLength(arg, x);
            if (len < 0) { x++; continue; }
            if (len == 1) {
                if (arg[x] == '\'') out.writeBytes(new byte[] {'\'', '\\', '\'', '\''});
                else out.write(arg[x]);
            } else out.write(arg, x, len);
            x += len;
        }
        out.write('\'');
        return out.toByteArray();
    }

    /** php_escape_shell_cmd: shell metacharacters escaped; a quote only when it has no partner. */
    public static byte[] escapeCmd(byte[] cmd) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(cmd.length * 2);
        int partner = -1;
        for (int x = 0; x < cmd.length; ) {
            int len = mbLength(cmd, x);
            if (len < 0) { x++; continue; }
            if (len > 1) { out.write(cmd, x, len); x += len; continue; }
            byte c = cmd[x];
            switch (c) {
                case '"', '\'' -> {
                    int found;
                    if (partner < 0 && (found = indexOf(cmd, c, x + 1)) >= 0) partner = found;
                    else if (partner >= 0 && cmd[partner] == c) partner = -1;
                    else out.write('\\');
                    out.write(c);
                }
                case '#', '&', ';', '`', '|', '*', '?', '~', '<', '>', '^', '(', ')', '[', ']', '{', '}', '$', '\\', 0x0A, (byte) 0xFF -> {
                    out.write('\\');
                    out.write(c);
                }
                default -> out.write(c);
            }
            x++;
        }
        return out.toByteArray();
    }

    private static int indexOf(byte[] s, byte c, int from) {
        for (int i = from; i < s.length; i++) if (s[i] == c) return i;
        return -1;
    }

    private static final String[] MIME = {"application/octet-stream", "image/gif", "image/jpeg", "image/png",
            "application/x-shockwave-flash", "image/psd", "image/bmp", "image/tiff", "image/tiff",
            "application/octet-stream", "image/jp2", "application/octet-stream", "application/octet-stream",
            "application/x-shockwave-flash", "image/iff", "image/vnd.wap.wbmp", "image/xbm",
            "image/vnd.microsoft.icon", "image/webp", "image/avif", "image/heif", "image/svg+xml"};
    private static final String[] EXTENSION = {null, "gif", "jpeg", "png", "swf", "psd", "bmp", "tiff", "tiff", "jpc",
            "jp2", "jpx", "jb2", "swf", "iff", "bmp", "xbm", "ico", "webp", "avif", "heif", "svg"};

    /** image_type_to_mime_type(): application/octet-stream for a type PHP does not know. */
    public static String imageMime(long type) {
        return type >= 0 && type < MIME.length ? MIME[(int) type] : MIME[0];
    }

    /** image_type_to_extension(): the extension (with the dot when asked), or null for an unknown type. */
    public static String imageExtension(long type, boolean dot) {
        String extension = type >= 1 && type < EXTENSION.length ? EXTENSION[(int) type] : null;
        return extension == null ? null : dot ? "." + extension : extension;
    }
}
