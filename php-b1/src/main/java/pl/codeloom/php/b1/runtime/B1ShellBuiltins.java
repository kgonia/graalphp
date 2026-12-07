package pl.codeloom.php.b1.runtime;

import pl.codeloom.php.core.ShellCore;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** escapeshellarg(), escapeshellcmd(), image_type_to_mime_type(), image_type_to_extension(), gethostbyname() and
 * gethostbynamel(): ext/standard's small pure functions WordPress and WooCommerce call. */
final class B1ShellBuiltins extends B1Module {
    private static final int ESCAPE_ARG = 0, ESCAPE_CMD = 1, IMAGE_MIME = 2, IMAGE_EXTENSION = 3, HOST_BY_NAME = 4,
            HOST_BY_NAME_LIST = 5;

    static void register(B1BuiltinRegistry.Builder b) {
        B1ShellBuiltins m = new B1ShellBuiltins();
        b.add("escapeshellarg", m, ESCAPE_ARG);
        b.add("escapeshellcmd", m, ESCAPE_CMD);
        b.add("image_type_to_mime_type", m, IMAGE_MIME);
        b.add("image_type_to_extension", m, IMAGE_EXTENSION);
        b.add("gethostbyname", m, HOST_BY_NAME);
        b.add("gethostbynamel", m, HOST_BY_NAME_LIST);
    }

    @Override protected Object run(B1RequestContext ctx, B1Builtin fn, Object[] args) {
        switch (fn.id) {
            case ESCAPE_ARG, ESCAPE_CMD: {
                byte[] text = str(ctx, fn, args[0], 0);
                for (byte c : text) if (c == 0) throw valueError(ctx, fn, 0, "must not contain any null bytes");
                return text(fn.id == ESCAPE_ARG ? ShellCore.escapeArg(text) : ShellCore.escapeCmd(text));
            }
            case IMAGE_MIME: return ascii(ShellCore.imageMime(lng(ctx, fn, args[0], 0)));
            case IMAGE_EXTENSION: {
                String extension = ShellCore.imageExtension(lng(ctx, fn, args[0], 0), bool(ctx, fn, args, 1, true));
                return extension == null ? Boolean.FALSE : ascii(extension);
            }
            case HOST_BY_NAME, HOST_BY_NAME_LIST: {
                byte[] name = str(ctx, fn, args[0], 0);
                if (name.length > 255) {
                    host(ctx).warning("Host name is too long, the limit is 255 characters");
                    return fn.id == HOST_BY_NAME ? args[0] : Boolean.FALSE;
                }
                List<String> found = addresses(B1Bytes.of(name).toString());
                if (fn.id == HOST_BY_NAME) return found.isEmpty() ? B1Bytes.wrap(name) : ascii(found.get(0));
                if (found.isEmpty()) return Boolean.FALSE;
                B1Array list = B1Array.hashed(found.size());
                for (String address : found) list.append(ctx, ascii(address));
                return list;
            }
            default: throw new IllegalStateException(fn.name);
        }
    }

    /** The IPv4 addresses of a host name, as the resolver lists them (an address literal answers itself). */
    private static List<String> addresses(String name) {
        Set<String> out = new LinkedHashSet<>();
        try {
            for (InetAddress address : InetAddress.getAllByName(name))
                if (address instanceof Inet4Address) out.add(address.getHostAddress());
        } catch (java.net.UnknownHostException | SecurityException ignored) {
            return List.of();
        }
        return new ArrayList<>(out);
    }
}
