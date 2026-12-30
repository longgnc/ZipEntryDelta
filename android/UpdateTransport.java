package io.nekohasekai.sfa.qingning;

import java.io.*;
import java.net.*;
import java.util.function.BooleanSupplier;

/** Same-origin immutable downloads; IPv6 direct first, Tunnel fallback; never follow redirects. */
public final class UpdateTransport {
    public interface Progress { void update(long bytes, long total); }
    public static void fetch(String[] routes, File target, long size, String sha, BooleanSupplier cancelled, Progress progress) throws Exception {
        Exception last = null;
        for (int i = 0; i < routes.length; i++) {
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("Update cancelled");
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(routes[i]).openConnection();
                connection.setInstanceFollowRedirects(false);
                connection.setConnectTimeout(i == 0 ? 2500 : 10000);
                connection.setReadTimeout(i == 0 ? 12000 : 30000);
                connection.setRequestProperty("Accept-Encoding", "identity");
                connection.setRequestProperty("Cache-Control", "no-cache");
                if (connection.getResponseCode() != 200) throw new IOException("Update HTTP error");
                long declared = connection.getContentLengthLong();
                if (declared > size || (sha != null && declared >= 0 && declared != size)) throw new IOException("Update size mismatch");
                long received = 0; byte[] buffer = new byte[65536];
                try (InputStream input = connection.getInputStream(); OutputStream output = new FileOutputStream(target)) {
                    int n; while ((n = input.read(buffer)) != -1) {
                        if (cancelled.getAsBoolean()) throw new InterruptedIOException("Update cancelled");
                        received += n; if (received > size) throw new IOException("Update exceeds limit");
                        output.write(buffer, 0, n); progress.update(received, size);
                    }
                }
                if (cancelled.getAsBoolean()) throw new InterruptedIOException("Update cancelled");
                if (sha != null && !ApkDelta.valid(target, size, sha)) throw new IOException("Update checksum mismatch");
                return;
            } catch (Exception e) { target.delete(); last = e; }
            finally { if (connection != null) connection.disconnect(); }
        }
        throw new IOException("无法下载更新，请检查网络后重试", last);
    }
}
