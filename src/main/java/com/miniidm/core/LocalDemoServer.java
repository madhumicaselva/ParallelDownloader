package com.miniidm.core;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Embedded HTTP/1.1 test server with full {@code Accept-Ranges: bytes} support and
 * configurable per-connection throttling so multi-threaded speedups are clearly visible offline.
 */
public class LocalDemoServer implements AutoCloseable {

    private static final Pattern RANGE_PATTERN = Pattern.compile("bytes=(\\d+)-(\\d*)");
    private static final int CHUNK_SIZE = 16 * 1024;

    private final long fileSizeBytes;
    private final int perConnectionKbPerSec;
    private HttpServer server;
    private ExecutorService serverPool;

    public LocalDemoServer(long fileSizeBytes, int perConnectionKbPerSec) {
        this.fileSizeBytes = fileSizeBytes;
        this.perConnectionKbPerSec = perConnectionKbPerSec;
    }

    public synchronized void start() throws IOException {
        if (server != null) {
            return;
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 64);
        serverPool = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "mini-idm-demo-http");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(serverPool);
        server.createContext("/demo-package.bin", this::handleDownloadRequest);
        server.start();
    }

    public String getDemoUrl() {
        if (server == null) {
            throw new IllegalStateException("LocalDemoServer is not started");
        }
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/demo-package.bin";
    }

    public boolean isRunning() {
        return server != null;
    }

    public static byte expectedByteAt(long offset) {
        return (byte) ((offset * 31L + 7L) & 0xFF);
    }

    private void handleDownloadRequest(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        Headers respHeaders = exchange.getResponseHeaders();
        respHeaders.set("Accept-Ranges", "bytes");
        respHeaders.set("Content-Type", "application/octet-stream");
        respHeaders.set("Content-Disposition", "attachment; filename=\"demo-package.bin\"");

        if ("HEAD".equalsIgnoreCase(method)) {
            respHeaders.set("Content-Length", Long.toString(fileSizeBytes));
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
            return;
        }

        if (!"GET".equalsIgnoreCase(method)) {
            exchange.sendResponseHeaders(405, -1);
            exchange.close();
            return;
        }

        long start = 0L;
        long end = fileSizeBytes - 1L;
        int statusCode = 200;

        String rangeHeader = exchange.getRequestHeaders().getFirst("Range");
        if (rangeHeader != null) {
            Matcher matcher = RANGE_PATTERN.matcher(rangeHeader.trim());
            if (!matcher.find()) {
                respHeaders.set("Content-Range", "bytes */" + fileSizeBytes);
                exchange.sendResponseHeaders(416, -1);
                exchange.close();
                return;
            }
            start = Long.parseLong(matcher.group(1));
            String endGroup = matcher.group(2);
            if (endGroup != null && !endGroup.isEmpty()) {
                end = Math.min(fileSizeBytes - 1L, Long.parseLong(endGroup));
            }
            if (start >= fileSizeBytes || start > end) {
                respHeaders.set("Content-Range", "bytes */" + fileSizeBytes);
                exchange.sendResponseHeaders(416, -1);
                exchange.close();
                return;
            }
            statusCode = 206;
            respHeaders.set("Content-Range", "bytes " + start + "-" + end + "/" + fileSizeBytes);
        }

        long contentLength = (end - start) + 1L;
        exchange.sendResponseHeaders(statusCode, contentLength);

        byte[] buffer = new byte[CHUNK_SIZE];
        long cursor = start;
        long bytesPerSecLimit = perConnectionKbPerSec > 0 ? perConnectionKbPerSec * 1024L : 0L;
        long streamStartNs = System.nanoTime();
        long sentBytes = 0L;

        try (OutputStream out = exchange.getResponseBody()) {
            while (cursor <= end) {
                int len = (int) Math.min(CHUNK_SIZE, (end - cursor) + 1L);
                for (int i = 0; i < len; i++) {
                    buffer[i] = expectedByteAt(cursor + i);
                }
                out.write(buffer, 0, len);
                cursor += len;
                sentBytes += len;

                if (bytesPerSecLimit > 0) {
                    long expectedNs = (long) (sentBytes * 1_000_000_000.0 / bytesPerSecLimit);
                    long actualNs = System.nanoTime() - streamStartNs;
                    long sleepMs = (expectedNs - actualNs) / 1_000_000L;
                    if (sleepMs > 2) {
                        try {
                            Thread.sleep(Math.min(sleepMs, 100L));
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                }
            }
            out.flush();
        } catch (IOException ignored) {
            // Client disconnected early (e.g. pause or cancel)
        } finally {
            exchange.close();
        }
    }

    @Override
    public synchronized void close() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (serverPool != null) {
            serverPool.shutdownNow();
            serverPool = null;
        }
    }
}
