package com.medbox.app.lansync;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

public class ResumableHttpDownloaderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    interface MiniHandler {
        void handle(String method, Map<String, String> headers, OutputStream out) throws IOException;
    }

    private static final class MiniHttpServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final Thread acceptThread;
        private final ExecutorService workers;
        private volatile boolean closed = false;

        MiniHttpServer(MiniHandler handler) throws IOException {
            this.serverSocket = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
            this.workers = Executors.newCachedThreadPool();
            this.acceptThread = new Thread(() -> {
                while (!closed) {
                    try {
                        Socket client = serverSocket.accept();
                        workers.execute(() -> handleClient(client, handler));
                    } catch (IOException ignored) {
                        if (closed) break;
                    }
                }
            }, "mini-http-test");
            this.acceptThread.setDaemon(true);
            this.acceptThread.start();
        }

        private static void handleClient(Socket client, MiniHandler handler) {
            try (Socket c = client) {
                c.setSoTimeout(5_000);
                BufferedReader reader = new BufferedReader(
                        new InputStreamReader(c.getInputStream(), StandardCharsets.US_ASCII));
                String requestLine = reader.readLine();
                if (requestLine == null) return;
                String method = requestLine.split(" ")[0].toUpperCase(Locale.US);
                Map<String, String> headers = new HashMap<>();
                String line;
                while ((line = reader.readLine()) != null && !line.isEmpty()) {
                    int idx = line.indexOf(':');
                    if (idx > 0) {
                        headers.put(
                                line.substring(0, idx).trim().toLowerCase(Locale.US),
                                line.substring(idx + 1).trim());
                    }
                }
                OutputStream out = c.getOutputStream();
                handler.handle(method, headers, out);
                out.flush();
            } catch (IOException ignored) {
                // test disconnect / expected fault injection
            }
        }

        int port() {
            return serverSocket.getLocalPort();
        }

        @Override
        public void close() {
            closed = true;
            try {
                serverSocket.close();
            } catch (IOException ignored) {}
            workers.shutdownNow();
        }
    }

    private static void writeHeaders(OutputStream out, int status, String reason, Map<String, String> headers) throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n");
        sb.append("Connection: close\r\n");
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            sb.append(entry.getKey()).append(": ").append(entry.getValue()).append("\r\n");
        }
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.US_ASCII));
    }

    private static int[] parseRangeHeader(String range, int totalLength) {
        if (range == null || !range.startsWith("bytes=")) return null;
        String spec = range.substring(6).trim();
        String[] parts = spec.split("-", -1);
        int start = Integer.parseInt(parts[0].trim());
        int end = (parts.length > 1 && !parts[1].trim().isEmpty())
                ? Math.min(totalLength - 1, Integer.parseInt(parts[1].trim()))
                : totalLength - 1;
        return new int[]{start, end};
    }

    @Test
    public void parseContentRangeHandlesValidAndInvalidHeaders() {
        ResumableHttpDownloader.ContentRange r1 = ResumableHttpDownloader.parseContentRange("bytes 1024-2047/4096");
        assertNotNull(r1);
        assertEquals(1024L, r1.start);
        assertEquals(2047L, r1.end);
        assertEquals(4096L, r1.total);

        ResumableHttpDownloader.ContentRange r2 = ResumableHttpDownloader.parseContentRange("bytes 0-99/*");
        assertNotNull(r2);
        assertEquals(0L, r2.start);
        assertEquals(99L, r2.end);
        assertEquals(-1L, r2.total);

        ResumableHttpDownloader.ContentRange r3 = ResumableHttpDownloader.parseContentRange("bytes */8192");
        assertNotNull(r3);
        assertEquals(-1L, r3.start);
        assertEquals(8192L, r3.total);

        assertNull(ResumableHttpDownloader.parseContentRange("items 0-10/20"));
        assertNull(ResumableHttpDownloader.parseContentRange("bytes 20-10/30"));
        assertNull(ResumableHttpDownloader.parseContentRange(null));
    }

    @Test
    public void autoReconnectsAndResumesAfterTruncatedStream() throws Exception {
        byte[] payload = makePayload(64 * 1024);
        AtomicInteger requestCount = new AtomicInteger(0);
        List<String> receivedRanges = Collections.synchronizedList(new ArrayList<>());

        try (MiniHttpServer server = new MiniHttpServer((method, headers, out) -> {
            int reqNo = requestCount.incrementAndGet();
            String range = headers.get("range");
            receivedRanges.add(range != null ? range : "");

            if (reqNo == 1) {
                Map<String, String> resp = new HashMap<>();
                resp.put("ETag", "\"v138-test\"");
                resp.put("Accept-Ranges", "bytes");
                resp.put("Content-Length", Integer.toString(payload.length));
                writeHeaders(out, 200, "OK", resp);
                out.write(payload, 0, 20_000);
                return;
            }
            if (reqNo == 2) {
                Map<String, String> resp = new HashMap<>();
                resp.put("Content-Length", "0");
                writeHeaders(out, 503, "Service Unavailable", resp);
                return;
            }
            int start = Integer.parseInt(range.substring(6).split("-")[0]);
            int remaining = payload.length - start;
            Map<String, String> resp = new HashMap<>();
            resp.put("ETag", "\"v138-test\"");
            resp.put("Accept-Ranges", "bytes");
            resp.put("Content-Range", "bytes " + start + "-" + (payload.length - 1) + "/" + payload.length);
            resp.put("Content-Length", Integer.toString(remaining));
            writeHeaders(out, 206, "Partial Content", resp);
            out.write(payload, start, remaining);
        })) {
            File dest = new File(tmp.getRoot(), "app-v138.apk");
            List<Boolean> reconnectFlags = new ArrayList<>();
            ResumableHttpDownloader downloader = new ResumableHttpDownloader(
                    4, 10L, 3_000, 3_000, 1, ResumableHttpDownloader.MIN_MULTITHREAD_BYTES);
            String url = "http://127.0.0.1:" + server.port() + "/file.apk";

            long bytes = downloader.download(url, dest, (received, total, percent, reconnecting, attempt, maxAttempts, resumedFrom) -> {
                if (reconnecting) reconnectFlags.add(true);
            });

            assertEquals(payload.length, bytes);
            assertArrayEquals(payload, Files.readAllBytes(dest.toPath()));
            assertFalse(ResumableHttpDownloader.partFileOf(dest).exists());
            assertFalse(ResumableHttpDownloader.metaFileOf(dest).exists());
            assertEquals(3, requestCount.get());
            assertEquals("", receivedRanges.get(0));
            assertEquals("bytes=20000-", receivedRanges.get(1));
            assertEquals("bytes=20000-", receivedRanges.get(2));
            assertTrue("Expected reconnecting status notifications", reconnectFlags.size() >= 2);
        }
    }

    @Test
    public void preservesPartFileAcrossCallsAndResumesOnSecondAttempt() throws Exception {
        byte[] payload = makePayload(40_000);
        AtomicInteger callStage = new AtomicInteger(0);
        List<String> rangeHeaders = Collections.synchronizedList(new ArrayList<>());

        try (MiniHttpServer server = new MiniHttpServer((method, headers, out) -> {
            int stage = callStage.incrementAndGet();
            String range = headers.get("range");
            rangeHeaders.add(range != null ? range : "");

            if (stage == 1) {
                Map<String, String> resp = new HashMap<>();
                resp.put("ETag", "\"bundle-v138\"");
                resp.put("Content-Length", Integer.toString(payload.length));
                writeHeaders(out, 200, "OK", resp);
                out.write(payload, 0, 15_000);
                return;
            }
            if (stage == 2) {
                Map<String, String> resp = new HashMap<>();
                resp.put("Content-Length", "0");
                writeHeaders(out, 502, "Bad Gateway", resp);
                return;
            }
            int start = Integer.parseInt(range.substring(6).split("-")[0]);
            int rem = payload.length - start;
            Map<String, String> resp = new HashMap<>();
            resp.put("ETag", "\"bundle-v138\"");
            resp.put("Content-Range", "bytes " + start + "-" + (payload.length - 1) + "/" + payload.length);
            resp.put("Content-Length", Integer.toString(rem));
            writeHeaders(out, 206, "Partial Content", resp);
            out.write(payload, start, rem);
        })) {
            File dest = new File(tmp.getRoot(), "bundle-v1.3.8.zip");
            String url = "http://127.0.0.1:" + server.port() + "/bundle.zip";
            ResumableHttpDownloader downloader = new ResumableHttpDownloader(
                    1, 10L, 3_000, 3_000, 1, ResumableHttpDownloader.MIN_MULTITHREAD_BYTES);

            try {
                downloader.download(url, dest, null);
                fail("Expected first attempt to fail after exhausting retries");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("再次点击可续传"));
            }

            File part = ResumableHttpDownloader.partFileOf(dest);
            assertTrue(part.exists());
            assertEquals(15_000L, part.length());

            final long[] observedResumedFrom = {0L};
            long bytes = downloader.download(url, dest, (received, total, percent, reconnecting, attempt, maxAttempts, resumedFrom) -> {
                if (resumedFrom > 0) observedResumedFrom[0] = resumedFrom;
            });

            assertEquals(payload.length, bytes);
            assertEquals(15_000L, observedResumedFrom[0]);
            assertEquals("bytes=15000-", rangeHeaders.get(2));
            assertArrayEquals(payload, Files.readAllBytes(dest.toPath()));
        }
    }

    @Test
    public void fallsBackCleanlyWhenServerReturns200InsteadOf206() throws Exception {
        byte[] payload = makePayload(300 * 1024);
        AtomicInteger getCount = new AtomicInteger(0);

        try (MiniHttpServer server = new MiniHttpServer((method, headers, out) -> {
            if ("HEAD".equals(method)) {
                Map<String, String> resp = new HashMap<>();
                resp.put("Accept-Ranges", "none");
                resp.put("Content-Length", Integer.toString(payload.length));
                writeHeaders(out, 200, "OK", resp);
                return;
            }
            int n = getCount.incrementAndGet();
            Map<String, String> resp = new HashMap<>();
            resp.put("Content-Length", Integer.toString(payload.length));
            writeHeaders(out, 200, "OK", resp);
            if (n == 1) {
                out.write(payload, 0, 8_000);
            } else {
                out.write(payload);
            }
        })) {
            File dest = new File(tmp.getRoot(), "no-range.apk");
            String url = "http://127.0.0.1:" + server.port() + "/no-range.apk";
            ResumableHttpDownloader downloader = new ResumableHttpDownloader(2, 10L, 3_000, 3_000);

            long bytes = downloader.download(url, dest, null);
            assertEquals(payload.length, bytes);
            assertArrayEquals(payload, Files.readAllBytes(dest.toPath()));
        }
    }

    @Test
    public void downloadsConcurrentlyWithFourThreadsByDefault() throws Exception {
        byte[] payload = makePayload(512 * 1024 + 37); // 非整除长度检验边界切分
        AtomicInteger headCount = new AtomicInteger(0);
        AtomicInteger activeInFlight = new AtomicInteger(0);
        AtomicInteger maxInFlight = new AtomicInteger(0);
        List<String> chunkRanges = Collections.synchronizedList(new ArrayList<>());

        try (MiniHttpServer server = new MiniHttpServer((method, headers, out) -> {
            if ("HEAD".equals(method)) {
                headCount.incrementAndGet();
                Map<String, String> resp = new HashMap<>();
                resp.put("Accept-Ranges", "bytes");
                resp.put("ETag", "\"multi-v143\"");
                resp.put("Content-Length", Integer.toString(payload.length));
                writeHeaders(out, 200, "OK", resp);
                return;
            }
            int cur = activeInFlight.incrementAndGet();
            maxInFlight.accumulateAndGet(cur, Math::max);
            try {
                String range = headers.get("range");
                chunkRanges.add(range != null ? range : "");
                int[] bounds = parseRangeHeader(range, payload.length);
                assertNotNull("Expected Range header for multi-thread chunk", bounds);
                int len = bounds[1] - bounds[0] + 1;
                Map<String, String> resp = new HashMap<>();
                resp.put("Accept-Ranges", "bytes");
                resp.put("ETag", "\"multi-v143\"");
                resp.put("Content-Range", "bytes " + bounds[0] + "-" + bounds[1] + "/" + payload.length);
                resp.put("Content-Length", Integer.toString(len));
                writeHeaders(out, 206, "Partial Content", resp);
                // 略微停顿以验证多线程确为并行拉取
                try { Thread.sleep(25); } catch (InterruptedException ignored) {}
                out.write(payload, bounds[0], len);
            } finally {
                activeInFlight.decrementAndGet();
            }
        })) {
            File dest = new File(tmp.getRoot(), "multi-v143.apk");
            String url = "http://127.0.0.1:" + server.port() + "/app.apk";
            ResumableHttpDownloader downloader = new ResumableHttpDownloader(4, 10L, 3_000, 3_000);
            AtomicInteger reportedThreads = new AtomicInteger(0);

            long bytes = downloader.downloadDetailed(url, dest,
                    (received, total, percent, reconnecting, attempt, maxAttempts, resumedFrom, threads, speedBps) -> {
                        if (threads > 0) reportedThreads.set(threads);
                    });

            assertEquals(payload.length, bytes);
            assertArrayEquals(payload, Files.readAllBytes(dest.toPath()));
            assertEquals(1, headCount.get());
            assertEquals(4, chunkRanges.size());
            assertEquals(4, reportedThreads.get());
            assertTrue("Expected concurrent chunk requests, observed max=" + maxInFlight.get(), maxInFlight.get() >= 2);
            assertFalse(ResumableHttpDownloader.partFileOf(dest).exists());
            assertFalse(ResumableHttpDownloader.metaFileOf(dest).exists());
        }
    }

    @Test
    public void multiThreadRecoversSingleChunkDropAndResumesAcrossCalls() throws Exception {
        byte[] payload = makePayload(512 * 1024);
        int chunkSize = payload.length / 4; // 128 KB per chunk
        AtomicInteger chunk2Requests = new AtomicInteger(0);
        List<String> secondCallRanges = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger phase = new AtomicInteger(1);

        try (MiniHttpServer server = new MiniHttpServer((method, headers, out) -> {
            if ("HEAD".equals(method)) {
                Map<String, String> resp = new HashMap<>();
                resp.put("Accept-Ranges", "bytes");
                resp.put("ETag", "\"resume-multi\"");
                resp.put("Content-Length", Integer.toString(payload.length));
                writeHeaders(out, 200, "OK", resp);
                return;
            }
            String range = headers.get("range");
            if (phase.get() == 2) {
                secondCallRanges.add(range != null ? range : "");
            }
            int[] bounds = parseRangeHeader(range, payload.length);
            assertNotNull(bounds);
            int start = bounds[0];
            int end = bounds[1];
            int len = end - start + 1;

            // 第 1 阶段故意让第 2 号分片（起始 256KB）截断并连续 503，迫使首次调用失败但保留其他 3 个已完成分片
            if (phase.get() == 1 && start >= chunkSize * 2 && start < chunkSize * 3) {
                int hit = chunk2Requests.incrementAndGet();
                if (hit == 1) {
                    Map<String, String> resp = new HashMap<>();
                    resp.put("ETag", "\"resume-multi\"");
                    resp.put("Content-Range", "bytes " + start + "-" + end + "/" + payload.length);
                    resp.put("Content-Length", Integer.toString(len));
                    writeHeaders(out, 206, "Partial Content", resp);
                    out.write(payload, start, 32 * 1024); // 只写 32KB 后断流
                    return;
                }
                Map<String, String> errResp = new HashMap<>();
                errResp.put("Content-Length", "0");
                writeHeaders(out, 503, "Service Unavailable", errResp);
                return;
            }

            Map<String, String> resp = new HashMap<>();
            resp.put("Accept-Ranges", "bytes");
            resp.put("ETag", "\"resume-multi\"");
            resp.put("Content-Range", "bytes " + start + "-" + end + "/" + payload.length);
            resp.put("Content-Length", Integer.toString(len));
            writeHeaders(out, 206, "Partial Content", resp);
            out.write(payload, start, len);
        })) {
            File dest = new File(tmp.getRoot(), "resume-multi.apk");
            String url = "http://127.0.0.1:" + server.port() + "/resume-multi.apk";
            ResumableHttpDownloader downloader = new ResumableHttpDownloader(1, 10L, 3_000, 3_000);

            try {
                downloader.downloadDetailed(url, dest, null);
                fail("Expected first multi-thread download to fail after chunk retry exhaustion");
            } catch (IOException expected) {
                assertTrue(expected.getMessage().contains("再次点击可续传"));
            }

            assertTrue(ResumableHttpDownloader.partFileOf(dest).exists());
            assertTrue(ResumableHttpDownloader.metaFileOf(dest).exists());

            // 第 2 阶段恢复网络：再次调用应只续传未完成的第 2 号分片剩余字节，不重下已完成的 3 个分片
            phase.set(2);
            final long[] observedResumedFrom = {0L};
            long bytes = downloader.downloadDetailed(url, dest,
                    (received, total, percent, reconnecting, attempt, maxAttempts, resumedFrom, threads, speedBps) -> {
                        if (resumedFrom > 0) observedResumedFrom[0] = resumedFrom;
                    });

            assertEquals(payload.length, bytes);
            assertArrayEquals(payload, Files.readAllBytes(dest.toPath()));
            assertEquals(1, secondCallRanges.size());
            assertEquals("bytes=" + (chunkSize * 2 + 32 * 1024) + "-" + (chunkSize * 3 - 1), secondCallRanges.get(0));
            assertEquals(chunkSize * 3 + 32 * 1024, observedResumedFrom[0]);
            assertFalse(ResumableHttpDownloader.partFileOf(dest).exists());
            assertFalse(ResumableHttpDownloader.metaFileOf(dest).exists());
        }
    }

    private static byte[] makePayload(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ((i * 31 + 17) & 0xFF);
        }
        return Arrays.copyOf(data, size);
    }
}
