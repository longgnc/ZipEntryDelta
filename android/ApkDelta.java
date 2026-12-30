package io.nekohasekai.sfa.qingning;

import java.io.*;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import java.util.zip.GZIPInputStream;

/** QNDELTA1. Reconstructs exact signed APK bytes, with bounded memory and output. */
public final class ApkDelta {
    public static String sha256(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        try (InputStream input = new FileInputStream(file)) {
            int n; while ((n = input.read(buffer)) != -1) digest.update(buffer, 0, n);
        }
        StringBuilder result = new StringBuilder();
        for (byte b : digest.digest()) result.append(String.format("%02x", b & 255));
        return result.toString();
    }
    public static boolean valid(File file, long size, String hash) throws Exception {
        return file.isFile() && file.length() == size && sha256(file).equals(hash);
    }
    private static long number(DataInputStream input, int length) throws IOException {
        long value = 0;
        for (int i = 0; i < length; i++) value |= (long) input.readUnsignedByte() << (8 * i);
        if (value < 0) throw new IOException("Invalid delta integer");
        return value;
    }
    private static String hash(DataInputStream input) throws IOException {
        byte[] bytes = new byte[32]; input.readFully(bytes);
        StringBuilder result = new StringBuilder();
        for (byte b : bytes) result.append(String.format("%02x", b & 255));
        return result.toString();
    }
    public static void apply(File base, File patch, File target, long size, String expected, BooleanSupplier cancelled) throws Exception {
        boolean success = false;
        if (target.exists()) throw new IOException("Output already exists");
        try (DataInputStream input = new DataInputStream(new GZIPInputStream(new FileInputStream(patch)));
             RandomAccessFile source = new RandomAccessFile(base, "r");
             OutputStream output = new BufferedOutputStream(new FileOutputStream(target))) {
            byte[] magic = new byte[8]; input.readFully(magic);
            if (!Arrays.equals(magic, new byte[]{81,78,68,69,76,84,65,49})) throw new IOException("Unknown delta");
            long baseSize = number(input, 8), targetSize = number(input, 8);
            if (baseSize != base.length() || targetSize != size || !hash(input).equals(sha256(base)) || !hash(input).equals(expected))
                throw new IOException("Delta identity mismatch");
            byte[] buffer = new byte[65536]; long written = 0;
            while (true) {
                if (cancelled.getAsBoolean()) throw new InterruptedIOException("Update cancelled");
                int op = input.readUnsignedByte();
                if (op == 255) break;
                if (op != 0 && op != 1) throw new IOException("Invalid delta operation");
                long offset = op == 0 ? number(input, 8) : 0;
                long count = number(input, 4);
                if (count <= 0 || count > buffer.length || count > size - written) throw new IOException("Delta output bounds");
                if (op == 0) {
                    if (offset > baseSize - count) throw new IOException("Delta source bounds");
                    source.seek(offset); source.readFully(buffer, 0, (int) count);
                } else input.readFully(buffer, 0, (int) count);
                output.write(buffer, 0, (int) count); written += count;
            }
            if (written != size || input.read() != -1) throw new IOException("Delta length mismatch");
            output.flush();
            if (!valid(target, size, expected)) throw new IOException("APK checksum mismatch");
            success = true;
        } finally { if (!success) target.delete(); }
    }
}
