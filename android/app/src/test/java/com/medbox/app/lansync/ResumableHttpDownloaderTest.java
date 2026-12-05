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
import java.util.concurrent.atomic.AtomicInteger;

public class ResumableHttpDownloaderTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    interface MiniHandler {
        void handle(Map<String, String> headers, OutputStream out) throws IOException;
    }

    private static final class MiniHttpServer implements AutoCloseable {
        private final ServerSocket serverSocket;
        private final Thread worker;
        private volatile boolean closed = false;

        MiniHttpServer(MiniHandler handler) throws IOException {
            this.serverSocket = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            this.worker = new Thread(() -> {
                while (!closed) {
                    try (Socket client = serverSocket.accept()) {
                        client.setSoTimeout(3_000);
                        BufferedReader reader = new BufferedReader(
                                new InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                        String requestLine = reader.readLine();
                        if (requestLine == null) continue;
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
                        OutputStream out = client.getOutputStream();
                        handler.handle(headers, out);
                        out.flush();
                    } catch (IOException ignored) {
                        if (closed) break;
                    }
                }
            }, "mini-http-test");
            this.worker.setDaemon(true);
            this.worker.start();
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

        try (MiniHttpServer server = new MiniHttpServer((headers, out) -> {
            int reqNo = requestCount.incrementAndGet();
            String range = headers.get("range");
            receivedRanges.add(range != null ? range : "");

            if (reqNo == 1) {
                Map<String, String> resp = new HashMap<>();
                resp.put("ETag", "\"v138-test\"");
                resp.put("Accept-Ranges", "bytes");
                resp.put("Content-Length", Integer.toString(payload.length));
                writeHeaders(out, 200, "OK", resp);
                // 只写 20KB 就断开，模拟弱网断流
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
            ResumableHttpDownloader downloader = new ResumableHttpDownloader(4, 10L, 3_000, 3_000);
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

        try (MiniHttpServer server = new MiniHttpServer((headers, out) -> {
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
            ResumableHttpDownloader downloader = new ResumableHttpDownloader(1, 10L, 3_000, 3_000);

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
        byte[] payload = makePayload(24_000);
        AtomicInteger reqCount = new AtomicInteger(0);

        try (MiniHttpServer server = new MiniHttpServer((headers, out) -> {
            int n = reqCount.incrementAndGet();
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

    private static byte[] makePayload(int size) {
        byte[] data = new byte[size];
        for (int i = 0; i < size; i++) {
            data[i] = (byte) ((i * 31 + 17) & 0xFF);
        }
        return Arrays.copyOf(data, size);
    }
}
