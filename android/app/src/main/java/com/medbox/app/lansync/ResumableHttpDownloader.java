package com.medbox.app.lansync;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Properties;

/**
 * 支持 HTTP Range 断点续传与网络波动自动重连的文件下载器。
 *
 * 设计要点：
 * 1. 下载过程写入 `<destPath>.part`，并把 url / etag / lastModified / totalBytes 存在 `<destPath>.part.meta`；
 * 2. 弱网断流、超时、5xx 或提前 EOF 时不删除 `.part` 分片，自动按退避间隔发起 `Range: bytes=<offset>-` 重连；
 * 3. 只要本轮重连读到新字节，即清零连续失败计数，大文件弱网下也能稳步拉完；
 * 4. 即使超过自动重连次数抛出异常，仍保留 `.part` 文件，用户再次点击下载时可从断点继续；
 * 5. 全部字节校验无误后原子移动到目标文件 `destFile` 并清理 `.part.meta`。
 */
final class ResumableHttpDownloader {

    static final int DEFAULT_MAX_RECONNECT_ATTEMPTS = 6;
    static final int DEFAULT_CONNECT_TIMEOUT_MS = 15_000;
    static final int DEFAULT_READ_TIMEOUT_MS = 60_000;
    static final int BUFFER_SIZE = 8 * 1024;
    static final int MAX_REDIRECTS = 6;
    static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36 Xiaoyaohe/1.3.8";

    interface ProgressListener {
        void onProgress(
                long received,
                long total,
                int percent,
                boolean reconnecting,
                int attempt,
                int maxAttempts,
                long resumedFrom
        );
    }

    static final class ContentRange {
        final long start;
        final long end;
        final long total;

        ContentRange(long start, long end, long total) {
            this.start = start;
            this.end = end;
            this.total = total;
        }
    }

    private final int maxReconnectAttempts;
    private final long retryBaseDelayMs;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    ResumableHttpDownloader() {
        this(DEFAULT_MAX_RECONNECT_ATTEMPTS, 1_000L, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    ResumableHttpDownloader(int maxReconnectAttempts, long retryBaseDelayMs, int connectTimeoutMs, int readTimeoutMs) {
        this.maxReconnectAttempts = Math.max(0, maxReconnectAttempts);
        this.retryBaseDelayMs = Math.max(0L, retryBaseDelayMs);
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
    }

    static File partFileOf(File destFile) {
        return new File(destFile.getAbsolutePath() + ".part");
    }

    static File metaFileOf(File destFile) {
        return new File(destFile.getAbsolutePath() + ".part.meta");
    }

    static void cleanupPartialFiles(File destFile) {
        if (destFile == null) return;
        File part = partFileOf(destFile);
        File meta = metaFileOf(destFile);
        if (part.exists()) part.delete();
        if (meta.exists()) meta.delete();
    }

    /**
     * 解析 HTTP Content-Range 头：
     * - `bytes 1024-2047/4096` -> ContentRange(1024, 2047, 4096)
     * - `bytes 1024-2047/*` -> ContentRange(1024, 2047, -1)
     * - `bytes *\/4096` -> ContentRange(-1, -1, 4096)
     */
    static ContentRange parseContentRange(String header) {
        if (header == null) return null;
        String trimmed = header.trim();
        if (!trimmed.toLowerCase(java.util.Locale.US).startsWith("bytes ")) {
            return null;
        }
        String spec = trimmed.substring(6).trim();
        int slash = spec.indexOf('/');
        if (slash <= 0 || slash >= spec.length() - 1) return null;

        String rangePart = spec.substring(0, slash).trim();
        String totalPart = spec.substring(slash + 1).trim();

        long total = -1;
        if (!"*".equals(totalPart)) {
            try {
                total = Long.parseLong(totalPart);
                if (total < 0) return null;
            } catch (NumberFormatException e) {
                return null;
            }
        }

        if ("*".equals(rangePart)) {
            return new ContentRange(-1, -1, total);
        }

        int dash = rangePart.indexOf('-');
        if (dash <= 0 || dash >= rangePart.length() - 1) return null;
        try {
            long start = Long.parseLong(rangePart.substring(0, dash).trim());
            long end = Long.parseLong(rangePart.substring(dash + 1).trim());
            if (start < 0 || end < start) return null;
            return new ContentRange(start, end, total);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    long download(String initialUrl, File destFile, ProgressListener listener) throws IOException {
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create parent dir: " + parent.getAbsolutePath());
        }

        File partFile = partFileOf(destFile);
        File metaFile = metaFileOf(destFile);

        Properties meta = loadMeta(metaFile);
        String savedUrl = meta.getProperty("url", "");
        long offset = 0L;
        long total = -1L;
        String savedEtag = "";
        String savedLastModified = "";

        if (partFile.exists() && partFile.length() > 0 && initialUrl.equals(savedUrl)) {
            offset = partFile.length();
            savedEtag = meta.getProperty("etag", "");
            savedLastModified = meta.getProperty("lastModified", "");
            try {
                total = Long.parseLong(meta.getProperty("totalBytes", "-1"));
            } catch (NumberFormatException ignored) {
                total = -1L;
            }
        } else {
            if (partFile.exists()) partFile.delete();
            if (metaFile.exists()) metaFile.delete();
        }

        long resumedFrom = offset;
        if (resumedFrom > 0 && listener != null) {
            int initPercent = total > 0 ? clampPercent((int) (offset * 100 / total)) : 0;
            listener.onProgress(offset, total, initPercent, false, 0, maxReconnectAttempts, resumedFrom);
        }

        int consecutiveFailures = 0;
        boolean resetOnceOnRangeMismatch = false;

        while (true) {
            HttpURLConnection conn = null;
            try {
                conn = openConnectionWithRedirects(initialUrl, offset, savedEtag, savedLastModified);
                int code = conn.getResponseCode();

                if (code == 416) {
                    ContentRange range = parseContentRange(conn.getHeaderField("Content-Range"));
                    conn.disconnect();
                    conn = null;
                    if (range != null && range.total > 0 && offset == range.total && partFile.exists() && partFile.length() == range.total) {
                        total = range.total;
                        finalizePartFile(partFile, destFile, metaFile);
                        if (listener != null) {
                            listener.onProgress(total, total, 100, false, 0, maxReconnectAttempts, resumedFrom);
                        }
                        return total;
                    }
                    // 分片超出或失效，清零重下一次
                    if (!resetOnceOnRangeMismatch) {
                        resetOnceOnRangeMismatch = true;
                        offset = 0L;
                        resumedFrom = 0L;
                        total = -1L;
                        savedEtag = "";
                        savedLastModified = "";
                        cleanupPartialFiles(destFile);
                        continue;
                    }
                    throw new NonRetryableHttpException("HTTP 416 Range Not Satisfiable");
                }

                if (code == 429 || (code >= 500 && code < 600)) {
                    String msg = conn.getResponseMessage();
                    conn.disconnect();
                    conn = null;
                    throw new IOException("HTTP " + code + ": " + msg);
                }

                if (code != HttpURLConnection.HTTP_OK && code != HttpURLConnection.HTTP_PARTIAL) {
                    String msg = conn.getResponseMessage();
                    conn.disconnect();
                    conn = null;
                    throw new NonRetryableHttpException("HTTP error " + code + ": " + msg);
                }

                boolean append = false;
                long contentLength = conn.getContentLengthLong();
                if (code == HttpURLConnection.HTTP_PARTIAL && offset > 0) {
                    ContentRange range = parseContentRange(conn.getHeaderField("Content-Range"));
                    if (range != null && range.start == offset) {
                        append = true;
                        if (range.total > 0) {
                            total = range.total;
                        } else if (contentLength > 0) {
                            total = offset + contentLength;
                        }
                    } else if (range == null) {
                        // 某些网关返回 206 但省略 Content-Range，仅在有正向长度时继续追加，否则重头拉取
                        append = true;
                        if (contentLength > 0) {
                            total = offset + contentLength;
                        }
                    } else {
                        // Content-Range 起点与本地断点不一致，防止拼接损坏，重头下载
                        conn.disconnect();
                        conn = null;
                        if (!resetOnceOnRangeMismatch) {
                            resetOnceOnRangeMismatch = true;
                            offset = 0L;
                            resumedFrom = 0L;
                            total = -1L;
                            savedEtag = "";
                            savedLastModified = "";
                            cleanupPartialFiles(destFile);
                            continue;
                        }
                        throw new NonRetryableHttpException("Unexpected Content-Range start: " + range.start + " vs offset " + offset);
                    }
                } else {
                    // HTTP 200：服务端不支持 Range 或资源已更新，从 0 重写
                    append = false;
                    if (offset > 0) {
                        offset = 0L;
                        resumedFrom = 0L;
                    }
                    total = contentLength > 0 ? contentLength : -1L;
                }

                String respEtag = conn.getHeaderField("ETag");
                String respLastModified = conn.getHeaderField("Last-Modified");
                if (respEtag != null && !respEtag.trim().isEmpty()) {
                    savedEtag = respEtag.trim();
                }
                if (respLastModified != null && !respLastModified.trim().isEmpty()) {
                    savedLastModified = respLastModified.trim();
                }
                saveMeta(metaFile, initialUrl, savedEtag, savedLastModified, total);

                long bytesInThisAttempt = 0L;
                long lastProgressNotify = 0L;

                try (InputStream in = conn.getInputStream();
                     OutputStream out = new FileOutputStream(partFile, append)) {
                    byte[] buffer = new byte[BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                        offset += read;
                        bytesInThisAttempt += read;
                        // 只要成功推进字节，清零连续失败计数
                        if (consecutiveFailures > 0) {
                            consecutiveFailures = 0;
                        }
                        long now = System.currentTimeMillis();
                        if (listener != null && (now - lastProgressNotify > 150 || (total > 0 && offset >= total))) {
                            lastProgressNotify = now;
                            int pct = total > 0 ? clampPercent((int) (offset * 100 / total)) : 0;
                            listener.onProgress(offset, total, pct, false, 0, maxReconnectAttempts, resumedFrom);
                        }
                    }
                    out.flush();
                }

                if (total > 0 && offset < total) {
                    throw new IOException("Download stream interrupted: expected " + total + " bytes, got " + offset);
                }
                if (offset <= 0) {
                    throw new IOException("Downloaded 0 bytes");
                }

                finalizePartFile(partFile, destFile, metaFile);
                if (listener != null) {
                    long finalTotal = total > 0 ? total : offset;
                    listener.onProgress(offset, finalTotal, 100, false, 0, maxReconnectAttempts, resumedFrom);
                }
                return offset;
            } catch (NonRetryableHttpException fatal) {
                throw fatal;
            } catch (IOException transientError) {
                if (partFile.exists()) {
                    offset = partFile.length();
                    if (offset > resumedFrom) {
                        resumedFrom = offset;
                    }
                }
                consecutiveFailures++;
                if (consecutiveFailures > maxReconnectAttempts) {
                    throw new IOException(
                            "网络中断，已尝试重连 " + maxReconnectAttempts + " 次（已缓存 "
                                    + ApkDistributionPlugin.formatBytes(offset) + "，再次点击可续传）："
                                    + transientError.getMessage(),
                            transientError
                    );
                }
                if (listener != null) {
                    int pct = total > 0 ? clampPercent((int) (offset * 100 / total)) : 0;
                    listener.onProgress(offset, total, pct, true, consecutiveFailures, maxReconnectAttempts, resumedFrom);
                }
                long sleepMs = retryBaseDelayMs * consecutiveFailures;
                if (sleepMs > 0) {
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new IOException("下载已中断", ie);
                    }
                }
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
    }

    private HttpURLConnection openConnectionWithRedirects(
            String initialUrl,
            long offset,
            String etag,
            String lastModified
    ) throws IOException {
        String currentUrl = initialUrl;
        int redirects = 0;
        while (redirects < MAX_REDIRECTS) {
            URL url = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (offset > 0) {
                conn.setRequestProperty("Range", "bytes=" + offset + "-");
                // 仅强 ETag 或 Last-Modified 可用于 If-Range，弱 ETag (W/...) 依据 RFC 7233 不应传入 If-Range
                if (etag != null && !etag.isEmpty() && !etag.startsWith("W/")) {
                    conn.setRequestProperty("If-Range", etag);
                } else if (lastModified != null && !lastModified.isEmpty()) {
                    conn.setRequestProperty("If-Range", lastModified);
                }
            }
            conn.connect();

            int code = conn.getResponseCode();
            if (code == HttpURLConnection.HTTP_MOVED_PERM
                    || code == HttpURLConnection.HTTP_MOVED_TEMP
                    || code == HttpURLConnection.HTTP_SEE_OTHER
                    || code == 307
                    || code == 308) {
                String loc = conn.getHeaderField("Location");
                conn.disconnect();
                if (loc == null || loc.isEmpty()) {
                    throw new IOException("HTTP redirect without Location header (code " + code + ")");
                }
                currentUrl = new URL(url, loc).toExternalForm();
                redirects++;
                continue;
            }
            return conn;
        }
        throw new IOException("Too many HTTP redirects");
    }

    private static void finalizePartFile(File partFile, File destFile, File metaFile) throws IOException {
        if (destFile.exists() && !destFile.delete()) {
            throw new IOException("Cannot replace existing destination file: " + destFile.getAbsolutePath());
        }
        if (!partFile.renameTo(destFile)) {
            try (InputStream in = new FileInputStream(partFile);
                 OutputStream out = new FileOutputStream(destFile)) {
                byte[] buf = new byte[BUFFER_SIZE];
                int read;
                while ((read = in.read(buf)) > 0) {
                    out.write(buf, 0, read);
                }
                out.flush();
            }
            partFile.delete();
        }
        if (metaFile.exists()) {
            metaFile.delete();
        }
    }

    private static Properties loadMeta(File metaFile) {
        Properties props = new Properties();
        if (metaFile == null || !metaFile.exists()) return props;
        try (InputStream in = new FileInputStream(metaFile)) {
            props.load(in);
        } catch (IOException ignored) {
            // 忽略损坏的 meta，按新下载处理
        }
        return props;
    }

    private static void saveMeta(File metaFile, String url, String etag, String lastModified, long totalBytes) {
        if (metaFile == null) return;
        Properties props = new Properties();
        props.setProperty("url", url != null ? url : "");
        if (etag != null && !etag.isEmpty()) props.setProperty("etag", etag);
        if (lastModified != null && !lastModified.isEmpty()) props.setProperty("lastModified", lastModified);
        if (totalBytes > 0) props.setProperty("totalBytes", Long.toString(totalBytes));
        try (OutputStream out = new FileOutputStream(metaFile)) {
            props.store(out, "medbox resumable download metadata");
        } catch (IOException ignored) {
            // 元信息写入失败不应中断主下载流
        }
    }

    private static int clampPercent(int value) {
        if (value < 0) return 0;
        if (value > 100) return 100;
        return value;
    }

    static final class NonRetryableHttpException extends IOException {
        NonRetryableHttpException(String message) {
            super(message);
        }
    }
}
