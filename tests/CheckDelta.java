import io.nekohasekai.sfa.qingning.ApkDelta;
import java.io.File;
import java.io.InterruptedIOException;
import java.nio.file.Files;

/** Desktop interoperability check. Requires JDK 17, no Android SDK. */
public final class CheckDelta {
    public static void main(String[] args) throws Exception {
        File old = new File(args[0]), patch = new File(args[1]);
        File expected = new File(args[2]), output = new File(args[3]);
        String hash = ApkDelta.sha256(expected);
        long size = expected.length();
        try {
            ApkDelta.apply(old, patch, output, size, hash, () -> true);
            throw new AssertionError("Expected cancellation");
        } catch (InterruptedIOException cancelled) {
            if (output.exists()) throw new AssertionError("Cancelled output left behind");
        }
        ApkDelta.apply(old, patch, output, size, hash, () -> false);
        if (Files.mismatch(expected.toPath(), output.toPath()) != -1) {
            throw new AssertionError("Reconstructed bytes differ");
        }
        System.out.println("Java OK: cancellation, cleanup and byte-for-byte reconstruction");
    }
}
