package com.medbox.app.lansync;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 支持多线程 HTTP Range 分片并发下载、分片级断点续传与网络波动自动重连的下载器。
 *
 * 设计要点：
 * 1. 默认启用 4 线程并发分片下载（文件 ≥ 256 KB 且服务端支持 Range），显著提升弱网/高延迟链路的下载吞吐；
 * 2. 若服务端不支持 Range、文件体积较小或意外返回 200 OK，自动平滑降级为单线程断点续传；
 * 3. 多线程模式下通过 `FileChannel.write(ByteBuffer, position)` 无锁并发写入各自非重叠字节区间，
 *    并在 `<destPath>.part.meta` 持久化每个分片的精确断点（通过 `.part.meta.tmp` 原子更新）；
 * 4. 单个分片遇弱网断流、超时、429/5xx 时独立退避重连（字节推进即清零连续失败计数），失败后保留 `.part` 供下次续传；
 * 5. 全部字节校验无误后原子移动到目标文件 `destFile` 并清理分片元文件。
 */
public final class ResumableHttpDownloader {

    public static final int DEFAULT_THREAD_COUNT = 4;
    public static final int MAX_THREAD_COUNT = 8;
    public static final long MIN_MULTITHREAD_BYTES = 256L * 1024L;
    public static final int DEFAULT_MAX_RECONNECT_ATTEMPTS = 6;
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 15_000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 60_000;
    static final int BUFFER_SIZE = 8 * 1024;
    static final int MULTI_BUFFER_SIZE = 64 * 1024;
    static final int MAX_REDIRECTS = 6;
    static final String USER_AGENT =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36 Xiaoyaohe/1.4.3";

    public interface ProgressListener {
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

    public interface DetailedProgressListener {
        void onProgress(
                long received,
                long total,
                int percent,
                boolean reconnecting,
                int attempt,
                int maxAttempts,
                long resumedFrom,
                int threads,
                long speedBytesPerSec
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

    private static final class ProbeResult {
        final boolean supportsRange;
        final long totalBytes;
        final String etag;
        final String lastModified;

        ProbeResult(boolean supportsRange, long totalBytes, String etag, String lastModified) {
            this.supportsRange = supportsRange;
            this.totalBytes = totalBytes;
            this.etag = etag != null ? etag : "";
            this.lastModified = lastModified != null ? lastModified : "";
        }
    }

    private static final class ChunkState {
        final int index;
        final long start;
        final long end;
        volatile long pos;

        ChunkState(int index, long start, long end, long pos) {
            this.index = index;
            this.start = start;
            this.end = end;
            this.pos = pos;
        }

        boolean isDone() {
            return pos > end;
        }

        long downloadedBytes() {
            long done = pos - start;
            return Math.max(0L, Math.min(done, end - start + 1L));
        }
    }

    private final int maxReconnectAttempts;
    private final long retryBaseDelayMs;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;
    private final int threadCount;
    private final long minMultithreadBytes;

    public ResumableHttpDownloader() {
        this(
                DEFAULT_MAX_RECONNECT_ATTEMPTS,
                1_000L,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_READ_TIMEOUT_MS,
                DEFAULT_THREAD_COUNT,
                MIN_MULTITHREAD_BYTES
        );
    }

    public ResumableHttpDownloader(int threadCount) {
        this(
                DEFAULT_MAX_RECONNECT_ATTEMPTS,
                1_000L,
                DEFAULT_CONNECT_TIMEOUT_MS,
                DEFAULT_READ_TIMEOUT_MS,
                threadCount,
                MIN_MULTITHREAD_BYTES
        );
    }

    public ResumableHttpDownloader(int maxReconnectAttempts, long retryBaseDelayMs, int connectTimeoutMs, int readTimeoutMs) {
        this(
                maxReconnectAttempts,
                retryBaseDelayMs,
                connectTimeoutMs,
                readTimeoutMs,
                DEFAULT_THREAD_COUNT,
                MIN_MULTITHREAD_BYTES
        );
    }

    public ResumableHttpDownloader(
            int maxReconnectAttempts,
            long retryBaseDelayMs,
            int connectTimeoutMs,
            int readTimeoutMs,
            int threadCount,
            long minMultithreadBytes
    ) {
        this.maxReconnectAttempts = Math.max(0, maxReconnectAttempts);
        this.retryBaseDelayMs = Math.max(0L, retryBaseDelayMs);
        this.connectTimeoutMs = connectTimeoutMs;
        this.readTimeoutMs = readTimeoutMs;
        this.threadCount = clampThreads(threadCount);
        this.minMultithreadBytes = Math.max(1024L, minMultithreadBytes);
    }

    public static int clampThreads(int requested) {
        if (requested <= 0) return DEFAULT_THREAD_COUNT;
        if (requested > MAX_THREAD_COUNT) return MAX_THREAD_COUNT;
        return requested;
    }

    public static String formatBytes(long bytes) {
        if (bytes < 1024L) return bytes + " B";
        if (bytes < 1024L * 1024L) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    public static File partFileOf(File destFile) {
        return new File(destFile.getAbsolutePath() + ".part");
    }

    public static File metaFileOf(File destFile) {
        return new File(destFile.getAbsolutePath() + ".part.meta");
    }

    static File metaTmpFileOf(File destFile) {
        return new File(destFile.getAbsolutePath() + ".part.meta.tmp");
    }

    public static void cleanupPartialFiles(File destFile) {
        if (destFile == null) return;
        File part = partFileOf(destFile);
        File meta = metaFileOf(destFile);
        File metaTmp = metaTmpFileOf(destFile);
        if (part.exists()) part.delete();
        if (meta.exists()) meta.delete();
        if (metaTmp.exists()) metaTmp.delete();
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
        if (!trimmed.toLowerCase(Locale.US).startsWith("bytes ")) {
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

    public long download(String initialUrl, File destFile, ProgressListener listener) throws IOException {
        DetailedProgressListener adapted = listener == null
                ? null
                : (received, total, percent, reconnecting, attempt, maxAttempts, resumedFrom, threads, speedBytesPerSec) ->
                        listener.onProgress(received, total, percent, reconnecting, attempt, maxAttempts, resumedFrom);
        return downloadDetailed(initialUrl, destFile, adapted);
    }

    public long downloadDetailed(String initialUrl, File destFile, DetailedProgressListener listener) throws IOException {
        File parent = destFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("Cannot create parent dir: " + parent.getAbsolutePath());
        }

        if (threadCount > 1) {
            File partFile = partFileOf(destFile);
            File metaFile = metaFileOf(destFile);
            Properties savedMeta = loadMeta(metaFile);

            // 若已有合法的多线程分片断点缓存，直接恢复分片下载，省去额外探测往返
            if (canDirectlyResumeMulti(initialUrl, partFile, savedMeta)) {
                long savedTotal = parseLongSafe(savedMeta.getProperty("totalBytes"), -1L);
                String savedEtag = savedMeta.getProperty("etag", "");
                String savedLastModified = savedMeta.getProperty("lastModified", "");
                long result = tryDownloadMultiThread(
                        initialUrl,
                        destFile,
                        savedTotal,
                        savedEtag,
                        savedLastModified,
                        savedMeta,
                        listener
                );
                if (result > 0) {
                    return result;
                }
            } else {
                ProbeResult probe = probeRemoteFile(initialUrl);
                if (probe != null && probe.supportsRange && probe.totalBytes >= minMultithreadBytes) {
                    long result = tryDownloadMultiThread(
                            initialUrl,
                            destFile,
                            probe.totalBytes,
                            probe.etag,
                            probe.lastModified,
                            savedMeta,
                            listener
                    );
                    if (result > 0) {
                        return result;
                    }
                }
            }
        }

        return downloadSingleThread(initialUrl, destFile, listener);
    }

    private boolean canDirectlyResumeMulti(String initialUrl, File partFile, Properties meta) {
        if (!"multi".equals(meta.getProperty("mode"))) return false;
        if (!initialUrl.equals(meta.getProperty("url", ""))) return false;
        long total = parseLongSafe(meta.getProperty("totalBytes"), -1L);
        if (total < minMultithreadBytes) return false;
        if (!partFile.exists() || partFile.length() != total) return false;
        int chunkCount = (int) parseLongSafe(meta.getProperty("chunkCount"), 0L);
        return chunkCount > 0 && chunkCount <= MAX_THREAD_COUNT + 1;
    }

    /**
     * 探测目标 URL 是否支持字节 Range 及完整文件大小。
     * 优先发 HEAD；若服务端返回 405/501 或未提供 Accept-Ranges/Content-Length，再降级发 1 字节 Range GET 探测。
     * 探测出现不确定异常时返回 null，交由单线程路径接管（含完整重连与报错）。
     */
    private ProbeResult probeRemoteFile(String initialUrl) {
        int probeAttempts = maxReconnectAttempts > 0 ? 2 : 1;
        for (int attempt = 0; attempt < probeAttempts; attempt++) {
            HttpURLConnection headConn = null;
            try {
                headConn = openConnectionWithRedirects(initialUrl, "HEAD", -1L, -1L, null, null);
                int code = headConn.getResponseCode();
                if (code == HttpURLConnection.HTTP_OK) {
                    long length = headConn.getContentLengthLong();
                    String acceptRanges = headConn.getHeaderField("Accept-Ranges");
                    String etag = trimOrEmpty(headConn.getHeaderField("ETag"));
                    String lastModified = trimOrEmpty(headConn.getHeaderField("Last-Modified"));
                    boolean acceptsBytes = acceptRanges != null
                            && acceptRanges.toLowerCase(Locale.US).contains("bytes");
                    if (acceptsBytes && length > 0) {
                        return new ProbeResult(true, length, etag, lastModified);
                    }
                    if (length > 0 && length < minMultithreadBytes) {
                        // 小文件直接走单线程，不再额外发起 0-0 探测
                        return new ProbeResult(false, length, etag, lastModified);
                    }
                    break;
                } else if (code == HttpURLConnection.HTTP_BAD_METHOD || code == HttpURLConnection.HTTP_NOT_IMPLEMENTED) {
                    break;
                } else if ((code == 429 || (code >= 500 && code < 600)) && attempt + 1 < probeAttempts) {
                    sleepQuietly(retryBaseDelayMs);
                    continue;
                } else {
                    return null;
                }
            } catch (IOException ignored) {
                if (attempt + 1 < probeAttempts) {
                    sleepQuietly(retryBaseDelayMs);
                    continue;
                }
                return null;
            } finally {
                if (headConn != null) headConn.disconnect();
            }
        }

        // HEAD 未明确声明 Accept-Ranges 或返回 405 时，使用 1 字节 Range 探测
        HttpURLConnection rangeConn = null;
        try {
            rangeConn = openConnectionWithRedirects(initialUrl, "GET", 0L, 0L, null, null);
            int code = rangeConn.getResponseCode();
            if (code == HttpURLConnection.HTTP_PARTIAL) {
                ContentRange cr = parseContentRange(rangeConn.getHeaderField("Content-Range"));
                String etag = trimOrEmpty(rangeConn.getHeaderField("ETag"));
                String lastModified = trimOrEmpty(rangeConn.getHeaderField("Last-Modified"));
                drainQuietly(rangeConn);
                if (cr != null && cr.total > 0) {
                    return new ProbeResult(true, cr.total, etag, lastModified);
                }
            }
        } catch (IOException ignored) {
            return null;
        } finally {
            if (rangeConn != null) rangeConn.disconnect();
        }
        return null;
    }

    /**
     * 多线程分片下载核心实现。
     * 返回 >0 表示完整落盘的字节数；返回 -1 表示服务端不支持/拒绝分片 Range，需要静默回退单线程下载。
     */
    private long tryDownloadMultiThread(
            String initialUrl,
            File destFile,
            long total,
            String etag,
            String lastModified,
            Properties existingMeta,
            DetailedProgressListener listener
    ) throws IOException {
        File partFile = partFileOf(destFile);
        File metaFile = metaFileOf(destFile);

        ChunkState[] chunks = loadOrInitializeChunks(initialUrl, partFile, total, etag, lastModified, existingMeta);
        int activeThreads = Math.min(threadCount, countIncompleteChunks(chunks));
        if (activeThreads <= 0) {
            // 全部分片均已完成，校验长度后直接落盘
            if (partFile.exists() && partFile.length() == total) {
                finalizePartFile(partFile, destFile, metaFile);
                if (listener != null) {
                    listener.onProgress(total, total, 100, false, 0, maxReconnectAttempts, total, threadCount, 0L);
                }
                return total;
            }
            cleanupPartialFiles(destFile);
            chunks = createFreshChunks(total, chooseChunkCount(total));
            activeThreads = chunks.length;
        }

        long initialReceived = 0L;
        for (ChunkState chunk : chunks) {
            initialReceived += chunk.downloadedBytes();
        }
        final long resumedFrom = initialReceived;
        final AtomicLong totalReceived = new AtomicLong(initialReceived);
        final AtomicBoolean fallbackToSingle = new AtomicBoolean(false);
        final AtomicBoolean abortOthers = new AtomicBoolean(false);
        final AtomicReference<Throwable> firstFatal = new AtomicReference<>();

        final int reportedThreads = Math.max(1, activeThreads);
        final SpeedAndProgressTracker tracker = new SpeedAndProgressTracker(
                total,
                resumedFrom,
                reportedThreads,
                maxReconnectAttempts,
                listener
        );

        if (resumedFrom > 0) {
            tracker.emitImmediate(initialReceived, false, 0);
        }

        final Object metaLock = new Object();
        final AtomicLong lastMetaFlush = new AtomicLong(System.currentTimeMillis());
        final ChunkState[] finalChunks = chunks;
        final Runnable flushMeta = () -> {
            synchronized (metaLock) {
                saveMultiMeta(destFile, initialUrl, etag, lastModified, total, finalChunks);
            }
        };

        try (RandomAccessFile raf = new RandomAccessFile(partFile, "rw");
             FileChannel channel = raf.getChannel()) {
            if (raf.length() != total) {
                raf.setLength(total);
            }
            flushMeta.run();

            ExecutorService pool = Executors.newFixedThreadPool(reportedThreads, new DownloaderThreadFactory());
            List<Future<Void>> futures = new ArrayList<>(reportedThreads);

            try {
                for (ChunkState chunk : finalChunks) {
                    if (chunk.isDone()) continue;
                    Callable<Void> task = () -> {
                        downloadSingleChunk(
                                initialUrl,
                                etag,
                                lastModified,
                                total,
                                chunk,
                                channel,
                                totalReceived,
                                fallbackToSingle,
                                abortOthers,
                                tracker,
                                () -> {
                                    long now = System.currentTimeMillis();
                                    long prev = lastMetaFlush.get();
                                    if (now - prev >= 500L && lastMetaFlush.compareAndSet(prev, now)) {
                                        flushMeta.run();
                                    }
                                }
                        );
                        flushMeta.run();
                        return null;
                    };
                    futures.add(pool.submit(task));
                }

                for (Future<Void> future : futures) {
                    try {
                        future.get();
                    } catch (ExecutionException ee) {
                        Throwable cause = ee.getCause() != null ? ee.getCause() : ee;
                        firstFatal.compareAndSet(null, cause);
                        abortOthers.set(true);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        firstFatal.compareAndSet(null, new IOException("下载已中断", ie));
                        abortOthers.set(true);
                    }
                }
            } finally {
                pool.shutdownNow();
            }

            if (fallbackToSingle.get()) {
                // 服务端忽略 Range 返回 200 或资源版本变化：清掉分片缓存并平滑回退单线程
                channel.close();
                raf.close();
                cleanupPartialFiles(destFile);
                return -1L;
            }

            flushMeta.run();

            Throwable failure = firstFatal.get();
            if (failure != null) {
                if (failure instanceof IOException) throw (IOException) failure;
                throw new IOException(failure.getMessage(), failure);
            }

            for (ChunkState chunk : finalChunks) {
                if (!chunk.isDone()) {
                    throw new IOException("分片 " + chunk.index + " 未完整写入，请重试续传");
                }
            }
            if (totalReceived.get() != total || raf.length() != total) {
                throw new IOException("下载校验异常：预期 " + total + " 字节，实际 " + totalReceived.get() + " 字节");
            }

            channel.force(false);
        }

        finalizePartFile(partFile, destFile, metaFile);
        tracker.emitImmediate(total, false, 0);
        return total;
    }

    private void downloadSingleChunk(
            String initialUrl,
            String etag,
            String lastModified,
            long total,
            ChunkState chunk,
            FileChannel channel,
            AtomicLong totalReceived,
            AtomicBoolean fallbackToSingle,
            AtomicBoolean abortOthers,
            SpeedAndProgressTracker tracker,
            Runnable maybeFlushMeta
    ) throws IOException {
        int consecutiveFailures = 0;
        byte[] buffer = new byte[MULTI_BUFFER_SIZE];
        ByteBuffer byteBuffer = ByteBuffer.wrap(buffer);

        while (!chunk.isDone()) {
            if (abortOthers.get() || Thread.currentThread().isInterrupted()) {
                return;
            }
            HttpURLConnection conn = null;
            try {
                long reqStart = chunk.pos;
                long reqEnd = chunk.end;
                conn = openConnectionWithRedirects(initialUrl, "GET", reqStart, reqEnd, etag, lastModified);
                int code = conn.getResponseCode();

                if (code == HttpURLConnection.HTTP_OK) {
                    // 服务端忽略 Range 或 If-Range 失效（文件已变更）：通知全部线程降级至单线程
                    fallbackToSingle.set(true);
                    abortOthers.set(true);
                    return;
                }

                if (code == 416) {
                    fallbackToSingle.set(true);
                    abortOthers.set(true);
                    return;
                }

                if (code == 429 || (code >= 500 && code < 600)) {
                    String msg = conn.getResponseMessage();
                    throw new IOException("HTTP " + code + ": " + msg);
                }

                if (code != HttpURLConnection.HTTP_PARTIAL) {
                    String msg = conn.getResponseMessage();
                    throw new NonRetryableHttpException("HTTP error " + code + ": " + msg);
                }

                ContentRange range = parseContentRange(conn.getHeaderField("Content-Range"));
                if (range != null) {
                    if (range.start != reqStart || (range.total > 0 && range.total != total)) {
                        fallbackToSingle.set(true);
                        abortOthers.set(true);
                        return;
                    }
                }

                try (InputStream in = conn.getInputStream()) {
                    while (!chunk.isDone()) {
                        if (abortOthers.get() || Thread.currentThread().isInterrupted()) {
                            return;
                        }
                        long remainingInChunk = chunk.end - chunk.pos + 1L;
                        int toRead = (int) Math.min(buffer.length, remainingInChunk);
                        int read = in.read(buffer, 0, toRead);
                        if (read <= 0) {
                            break;
                        }

                        byteBuffer.clear();
                        byteBuffer.limit(read);
                        long writePos = chunk.pos;
                        while (byteBuffer.hasRemaining()) {
                            int written = channel.write(byteBuffer, writePos);
                            if (written <= 0) {
                                throw new IOException("Failed to write chunk bytes at offset " + writePos);
                            }
                            writePos += written;
                        }

                        chunk.pos = writePos;
                        long aggregate = totalReceived.addAndGet(read);
                        if (consecutiveFailures > 0) {
                            consecutiveFailures = 0;
                        }
                        tracker.onBytesAdvanced(aggregate);
                        maybeFlushMeta.run();
                    }
                }

                if (!chunk.isDone()) {
                    throw new IOException(
                            "Chunk " + chunk.index + " interrupted at " + chunk.pos + "/" + (chunk.end + 1));
                }
            } catch (NonRetryableHttpException fatal) {
                abortOthers.set(true);
                throw fatal;
            } catch (IOException transientError) {
                if (abortOthers.get() || fallbackToSingle.get()) {
                    return;
                }
                consecutiveFailures++;
                if (consecutiveFailures > maxReconnectAttempts) {
                    abortOthers.set(true);
                    long currentTotal = totalReceived.get();
                    throw new IOException(
                            "网络中断，已尝试重连 " + maxReconnectAttempts + " 次（已缓存 "
                                    + formatBytes(currentTotal) + "，再次点击可续传）："
                                    + transientError.getMessage(),
                            transientError
                    );
                }
                tracker.emitImmediate(totalReceived.get(), true, consecutiveFailures);
                long sleepMs = retryBaseDelayMs * consecutiveFailures;
                if (sleepMs > 0) {
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        abortOthers.set(true);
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

    private int chooseChunkCount(long total) {
        int maxBySize = (int) Math.max(1L, total / (64L * 1024L));
        return Math.max(1, Math.min(threadCount, maxBySize));
    }

    private ChunkState[] loadOrInitializeChunks(
            String initialUrl,
            File partFile,
            long total,
            String etag,
            String lastModified,
            Properties existingMeta
    ) {
        boolean sameUrl = initialUrl.equals(existingMeta.getProperty("url", ""));
        String savedEtag = existingMeta.getProperty("etag", "");
        String savedLastModified = existingMeta.getProperty("lastModified", "");
        boolean etagCompatible = etag.isEmpty() || savedEtag.isEmpty() || etag.equals(savedEtag);
        boolean lastModCompatible = lastModified.isEmpty() || savedLastModified.isEmpty()
                || lastModified.equals(savedLastModified);

        // 1. 恢复已有的多线程分片进度
        if (sameUrl && etagCompatible && lastModCompatible
                && "multi".equals(existingMeta.getProperty("mode"))
                && partFile.exists() && partFile.length() == total
                && parseLongSafe(existingMeta.getProperty("totalBytes"), -1L) == total) {
            int count = (int) parseLongSafe(existingMeta.getProperty("chunkCount"), 0L);
            if (count > 0 && count <= MAX_THREAD_COUNT + 1) {
                ChunkState[] restored = new ChunkState[count];
                boolean valid = true;
                long expectedStart = 0L;
                for (int i = 0; i < count; i++) {
                    long start = parseLongSafe(existingMeta.getProperty("chunk." + i + ".start"), -1L);
                    long end = parseLongSafe(existingMeta.getProperty("chunk." + i + ".end"), -1L);
                    long pos = parseLongSafe(existingMeta.getProperty("chunk." + i + ".pos"), -1L);
                    if (start != expectedStart || end < start || pos < start || pos > end + 1L) {
                        valid = false;
                        break;
                    }
                    restored[i] = new ChunkState(i, start, end, pos);
                    expectedStart = end + 1L;
                }
                if (valid && expectedStart == total) {
                    return restored;
                }
            }
        }

        // 2. 兼容继承旧版单线程留下的 .part 前缀，把剩余字节切分为多线程继续拉取
        if (sameUrl && etagCompatible && lastModCompatible
                && !"multi".equals(existingMeta.getProperty("mode"))
                && partFile.exists() && partFile.length() > 0 && partFile.length() < total) {
            long existingPrefix = partFile.length();
            long remaining = total - existingPrefix;
            int tailChunks = chooseChunkCount(remaining);
            ChunkState[] adopted = new ChunkState[tailChunks + 1];
            adopted[0] = new ChunkState(0, 0L, existingPrefix - 1L, existingPrefix);
            long baseSize = remaining / tailChunks;
            long rem = remaining % tailChunks;
            long cursor = existingPrefix;
            for (int i = 0; i < tailChunks; i++) {
                long len = baseSize + (i < rem ? 1L : 0L);
                adopted[i + 1] = new ChunkState(i + 1, cursor, cursor + len - 1L, cursor);
                cursor += len;
            }
            return adopted;
        }

        // 3. 重新开始多线程分片
        if (partFile.exists()) partFile.delete();
        return createFreshChunks(total, chooseChunkCount(total));
    }

    private static ChunkState[] createFreshChunks(long total, int count) {
        ChunkState[] chunks = new ChunkState[count];
        long baseSize = total / count;
        long rem = total % count;
        long cursor = 0L;
        for (int i = 0; i < count; i++) {
            long len = baseSize + (i < rem ? 1L : 0L);
            chunks[i] = new ChunkState(i, cursor, cursor + len - 1L, cursor);
            cursor += len;
        }
        return chunks;
    }

    private static int countIncompleteChunks(ChunkState[] chunks) {
        int n = 0;
        for (ChunkState chunk : chunks) {
            if (!chunk.isDone()) n++;
        }
        return n;
    }

    private long downloadSingleThread(String initialUrl, File destFile, DetailedProgressListener listener) throws IOException {
        File partFile = partFileOf(destFile);
        File metaFile = metaFileOf(destFile);

        Properties meta = loadMeta(metaFile);
        String savedUrl = meta.getProperty("url", "");
        String savedMode = meta.getProperty("mode", "single");
        long offset = 0L;
        long total = -1L;
        String savedEtag = "";
        String savedLastModified = "";

        if (!"multi".equals(savedMode) && partFile.exists() && partFile.length() > 0 && initialUrl.equals(savedUrl)) {
            offset = partFile.length();
            savedEtag = meta.getProperty("etag", "");
            savedLastModified = meta.getProperty("lastModified", "");
            total = parseLongSafe(meta.getProperty("totalBytes"), -1L);
        } else {
            cleanupPartialFiles(destFile);
        }

        long resumedFrom = offset;
        SpeedAndProgressTracker tracker = new SpeedAndProgressTracker(
                total,
                resumedFrom,
                1,
                maxReconnectAttempts,
                listener
        );
        if (resumedFrom > 0) {
            tracker.emitImmediate(offset, false, 0);
        }

        int consecutiveFailures = 0;
        boolean resetOnceOnRangeMismatch = false;

        while (true) {
            HttpURLConnection conn = null;
            try {
                conn = openConnectionWithRedirects(initialUrl, "GET", offset > 0 ? offset : -1L, -1L, savedEtag, savedLastModified);
                int code = conn.getResponseCode();

                if (code == 416) {
                    ContentRange range = parseContentRange(conn.getHeaderField("Content-Range"));
                    conn.disconnect();
                    conn = null;
                    if (range != null && range.total > 0 && offset == range.total && partFile.exists() && partFile.length() == range.total) {
                        total = range.total;
                        tracker.setTotal(total);
                        finalizePartFile(partFile, destFile, metaFile);
                        tracker.emitImmediate(total, false, 0);
                        return total;
                    }
                    if (!resetOnceOnRangeMismatch) {
                        resetOnceOnRangeMismatch = true;
                        offset = 0L;
                        resumedFrom = 0L;
                        total = -1L;
                        savedEtag = "";
                        savedLastModified = "";
                        tracker.reset(total, resumedFrom);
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
                        append = true;
                        if (contentLength > 0) {
                            total = offset + contentLength;
                        }
                    } else {
                        conn.disconnect();
                        conn = null;
                        if (!resetOnceOnRangeMismatch) {
                            resetOnceOnRangeMismatch = true;
                            offset = 0L;
                            resumedFrom = 0L;
                            total = -1L;
                            savedEtag = "";
                            savedLastModified = "";
                            tracker.reset(total, resumedFrom);
                            cleanupPartialFiles(destFile);
                            continue;
                        }
                        throw new NonRetryableHttpException("Unexpected Content-Range start: " + range.start + " vs offset " + offset);
                    }
                } else {
                    append = false;
                    if (offset > 0) {
                        offset = 0L;
                        resumedFrom = 0L;
                    }
                    total = contentLength > 0 ? contentLength : -1L;
                }

                tracker.setTotal(total);
                String respEtag = conn.getHeaderField("ETag");
                String respLastModified = conn.getHeaderField("Last-Modified");
                if (respEtag != null && !respEtag.trim().isEmpty()) {
                    savedEtag = respEtag.trim();
                }
                if (respLastModified != null && !respLastModified.trim().isEmpty()) {
                    savedLastModified = respLastModified.trim();
                }
                saveSingleMeta(destFile, initialUrl, savedEtag, savedLastModified, total);

                try (InputStream in = conn.getInputStream();
                     OutputStream out = new FileOutputStream(partFile, append)) {
                    byte[] buffer = new byte[BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) > 0) {
                        out.write(buffer, 0, read);
                        offset += read;
                        if (consecutiveFailures > 0) {
                            consecutiveFailures = 0;
                        }
                        tracker.onBytesAdvanced(offset);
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
                long finalTotal = total > 0 ? total : offset;
                tracker.setTotal(finalTotal);
                tracker.emitImmediate(offset, false, 0);
                return offset;
            } catch (NonRetryableHttpException fatal) {
                throw fatal;
            } catch (IOException transientError) {
                if (partFile.exists()) {
                    offset = partFile.length();
                    if (offset > resumedFrom) {
                        resumedFrom = offset;
                        tracker.setResumedFrom(resumedFrom);
                    }
                }
                consecutiveFailures++;
                if (consecutiveFailures > maxReconnectAttempts) {
                    throw new IOException(
                            "网络中断，已尝试重连 " + maxReconnectAttempts + " 次（已缓存 "
                                    + formatBytes(offset) + "，再次点击可续传）："
                                    + transientError.getMessage(),
                            transientError
                    );
                }
                tracker.emitImmediate(offset, true, consecutiveFailures);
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
            String method,
            long rangeStart,
            long rangeEnd,
            String etag,
            String lastModified
    ) throws IOException {
        String currentUrl = initialUrl;
        int redirects = 0;
        while (redirects < MAX_REDIRECTS) {
            URL url = new URL(currentUrl);
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (rangeStart >= 0) {
                String rangeHeader = rangeEnd >= rangeStart
                        ? ("bytes=" + rangeStart + "-" + rangeEnd)
                        : ("bytes=" + rangeStart + "-");
                conn.setRequestProperty("Range", rangeHeader);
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

    private static void sleepQuietly(long ms) {
        if (ms <= 0L) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
        }
    }

    private static void drainQuietly(HttpURLConnection conn) {
        try (InputStream in = conn.getInputStream()) {
            byte[] buf = new byte[256];
            while (in.read(buf) > 0) {
                // drain tiny probe body
            }
        } catch (IOException ignored) {
            // ignore
        }
    }

    private static void finalizePartFile(File partFile, File destFile, File metaFile) throws IOException {
        if (destFile.exists() && !destFile.delete()) {
            throw new IOException("Cannot replace existing destination file: " + destFile.getAbsolutePath());
        }
        if (!partFile.renameTo(destFile)) {
            try (InputStream in = new FileInputStream(partFile);
                 OutputStream out = new FileOutputStream(destFile)) {
                byte[] buf = new byte[MULTI_BUFFER_SIZE];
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
        File tmp = metaTmpFileOf(destFile);
        if (tmp.exists()) {
            tmp.delete();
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

    private static void saveSingleMeta(File destFile, String url, String etag, String lastModified, long totalBytes) {
        Properties props = new Properties();
        props.setProperty("mode", "single");
        props.setProperty("url", url != null ? url : "");
        if (etag != null && !etag.isEmpty()) props.setProperty("etag", etag);
        if (lastModified != null && !lastModified.isEmpty()) props.setProperty("lastModified", lastModified);
        if (totalBytes > 0) props.setProperty("totalBytes", Long.toString(totalBytes));
        writeMetaAtomically(destFile, props);
    }

    private static void saveMultiMeta(
            File destFile,
            String url,
            String etag,
            String lastModified,
            long totalBytes,
            ChunkState[] chunks
    ) {
        Properties props = new Properties();
        props.setProperty("mode", "multi");
        props.setProperty("url", url != null ? url : "");
        if (etag != null && !etag.isEmpty()) props.setProperty("etag", etag);
        if (lastModified != null && !lastModified.isEmpty()) props.setProperty("lastModified", lastModified);
        props.setProperty("totalBytes", Long.toString(totalBytes));
        props.setProperty("chunkCount", Integer.toString(chunks.length));
        for (int i = 0; i < chunks.length; i++) {
            props.setProperty("chunk." + i + ".start", Long.toString(chunks[i].start));
            props.setProperty("chunk." + i + ".end", Long.toString(chunks[i].end));
            props.setProperty("chunk." + i + ".pos", Long.toString(chunks[i].pos));
        }
        writeMetaAtomically(destFile, props);
    }

    private static void writeMetaAtomically(File destFile, Properties props) {
        if (destFile == null) return;
        File metaFile = metaFileOf(destFile);
        File tmpFile = metaTmpFileOf(destFile);
        try (OutputStream out = new FileOutputStream(tmpFile)) {
            props.store(out, "medbox resumable download metadata");
            out.flush();
        } catch (IOException ignored) {
            return;
        }
        if (metaFile.exists() && !tmpFile.renameTo(metaFile)) {
            metaFile.delete();
            tmpFile.renameTo(metaFile);
        } else if (!metaFile.exists()) {
            tmpFile.renameTo(metaFile);
        }
    }

    private static long parseLongSafe(String raw, long fallback) {
        if (raw == null || raw.isEmpty()) return fallback;
        try {
            return Long.parseLong(raw.trim());
        } catch (NumberFormatException ignored) {
            return fallback;
        }
    }

    private static String trimOrEmpty(String raw) {
        return raw == null ? "" : raw.trim();
    }

    private static int clampPercent(int value) {
        if (value < 0) return 0;
        if (value > 100) return 100;
        return value;
    }

    /** 线程安全的进度与实时下载速率追踪器（150ms 节流 + 滑动平滑速率）。 */
    private static final class SpeedAndProgressTracker {
        private final DetailedProgressListener listener;
        private final int maxAttempts;
        private final int threads;
        private volatile long total;
        private volatile long resumedFrom;
        private long lastNotifyMs = 0L;
        private long lastSampleMs;
        private long lastSampleBytes;
        private double smoothedSpeedBps = 0.0;

        SpeedAndProgressTracker(
                long total,
                long resumedFrom,
                int threads,
                int maxAttempts,
                DetailedProgressListener listener
        ) {
            this.total = total;
            this.resumedFrom = resumedFrom;
            this.threads = threads;
            this.maxAttempts = maxAttempts;
            this.listener = listener;
            this.lastSampleMs = System.currentTimeMillis();
            this.lastSampleBytes = resumedFrom;
        }

        void setTotal(long total) {
            this.total = total;
        }

        void setResumedFrom(long resumedFrom) {
            this.resumedFrom = resumedFrom;
        }

        synchronized void reset(long total, long resumedFrom) {
            this.total = total;
            this.resumedFrom = resumedFrom;
            this.lastSampleMs = System.currentTimeMillis();
            this.lastSampleBytes = resumedFrom;
            this.smoothedSpeedBps = 0.0;
        }

        synchronized void onBytesAdvanced(long received) {
            if (listener == null) return;
            long now = System.currentTimeMillis();
            long sampleElapsed = now - lastSampleMs;
            if (sampleElapsed >= 300L) {
                long delta = Math.max(0L, received - lastSampleBytes);
                double instant = (delta * 1000.0) / sampleElapsed;
                smoothedSpeedBps = smoothedSpeedBps <= 0.0
                        ? instant
                        : (smoothedSpeedBps * 0.6 + instant * 0.4);
                lastSampleMs = now;
                lastSampleBytes = received;
            }
            long curTotal = total;
            boolean finished = curTotal > 0 && received >= curTotal;
            if (now - lastNotifyMs > 150L || finished) {
                lastNotifyMs = now;
                int pct = curTotal > 0 ? clampPercent((int) (received * 100 / curTotal)) : 0;
                listener.onProgress(
                        received,
                        curTotal,
                        pct,
                        false,
                        0,
                        maxAttempts,
                        resumedFrom,
                        threads,
                        Math.round(smoothedSpeedBps)
                );
            }
        }

        synchronized void emitImmediate(long received, boolean reconnecting, int attempt) {
            if (listener == null) return;
            lastNotifyMs = System.currentTimeMillis();
            long curTotal = total;
            int pct = curTotal > 0 ? clampPercent((int) (received * 100 / curTotal)) : 0;
            listener.onProgress(
                    received,
                    curTotal,
                    pct,
                    reconnecting,
                    attempt,
                    maxAttempts,
                    resumedFrom,
                    threads,
                    reconnecting ? 0L : Math.round(smoothedSpeedBps)
            );
        }
    }

    private static final class DownloaderThreadFactory implements ThreadFactory {
        private final AtomicInteger seq = new AtomicInteger(1);

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "medbox-dl-" + seq.getAndIncrement());
            t.setDaemon(true);
            return t;
        }
    }

    static final class NonRetryableHttpException extends IOException {
        NonRetryableHttpException(String message) {
            super(message);
        }
    }
}
