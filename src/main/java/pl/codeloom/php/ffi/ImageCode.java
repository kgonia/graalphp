package pl.codeloom.php.ffi;

/**
 * Whether code runs while a native image is built or inside one, read as GraalVM's
 * {@code org.graalvm.nativeimage.ImageInfo} reads it (the {@code org.graalvm.nativeimage.imagecode} system property),
 * so that the FFM bindings load on a stock JDK without the GraalVM SDK on the class path (B1's Truffle-free build).
 */
final class ImageCode {
    private static final String KEY = "org.graalvm.nativeimage.imagecode";

    private ImageCode() {
    }

    /** ImageInfo.inImageBuildtimeCode(). */
    static boolean buildtime() {
        return "buildtime".equals(System.getProperty(KEY));
    }

    /** ImageInfo.inImageRuntimeCode(). */
    static boolean runtime() {
        return "runtime".equals(System.getProperty(KEY));
    }
}
