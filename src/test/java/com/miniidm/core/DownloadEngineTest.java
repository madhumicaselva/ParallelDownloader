package com.miniidm.core;

import com.miniidm.model.DownloadProgressSnapshot;
import com.miniidm.model.DownloadStatus;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DownloadEngineTest {

    @Test
    void multiThreadedDownloadWritesExactBytesAcrossSegments(@TempDir Path tempDir) throws Exception {
        long size = 512 * 1024 + 137; // non-multiple of 8/16 to test remainder byte distribution
        try (LocalDemoServer server = new LocalDemoServer(size, 0)) {
            server.start();

            DownloadEngine engine = new DownloadEngine();
            engine.startDownload(server.getDemoUrl(), tempDir, 12);
            engine.awaitCurrentPhase();

            DownloadProgressSnapshot snap = engine.getSnapshot();
            assertEquals(DownloadStatus.COMPLETED, snap.status());
            assertEquals(12, snap.segments().size());
            assertEquals(size, snap.downloadedBytes());

            Path downloaded = engine.getTargetFile();
            assertNotNull(downloaded);
            assertTrue(Files.exists(downloaded));
            byte[] actual = Files.readAllBytes(downloaded);
            assertEquals(size, actual.length);
            for (int i = 0; i < actual.length; i++) {
                assertEquals(LocalDemoServer.expectedByteAt(i), actual[i], "Byte mismatch at offset " + i);
            }
        }
    }

    @Test
    void pauseAndResumePreservesByteOffsetsAndProducesExactFile(@TempDir Path tempDir) throws Exception {
        long size = 1024 * 1024; // 1 MB
        try (LocalDemoServer server = new LocalDemoServer(size, 250)) {
            server.start();

            DownloadEngine engine = new DownloadEngine();
            engine.startDownload(server.getDemoUrl(), tempDir, 8);

            // Wait until download has actively written some bytes
            long deadline = System.currentTimeMillis() + 5_000;
            while (System.currentTimeMillis() < deadline) {
                DownloadProgressSnapshot snap = engine.getSnapshot();
                if (snap.status() == DownloadStatus.DOWNLOADING && snap.downloadedBytes() > 32 * 1024) {
                    break;
                }
                Thread.sleep(40);
            }

            engine.pause();
            engine.awaitCurrentPhase();

            DownloadProgressSnapshot pausedSnap = engine.getSnapshot();
            assertEquals(DownloadStatus.PAUSED, pausedSnap.status());
            long bytesAtPause = pausedSnap.downloadedBytes();
            assertTrue(bytesAtPause > 0 && bytesAtPause < size,
                    "Expected partial progress at pause, got " + bytesAtPause);

            engine.resume();
            engine.awaitCurrentPhase();

            DownloadProgressSnapshot finalSnap = engine.getSnapshot();
            assertEquals(DownloadStatus.COMPLETED, finalSnap.status());
            assertEquals(size, finalSnap.downloadedBytes());

            byte[] actual = Files.readAllBytes(engine.getTargetFile());
            assertEquals(size, actual.length);
            for (int i = 0; i < actual.length; i++) {
                assertEquals(LocalDemoServer.expectedByteAt(i), actual[i], "Byte mismatch at offset " + i);
            }
        }
    }

    @Test
    void fallsBackToSingleStreamWhenRangeNotSupported(@TempDir Path tempDir) throws Exception {
        byte[] payload = new byte[128 * 1024];
        for (int i = 0; i < payload.length; i++) {
            payload[i] = LocalDemoServer.expectedByteAt(i);
        }

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 8);
        server.createContext("/plain.bin", exchange -> {
            if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Content-Length", Integer.toString(payload.length));
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
                return;
            }
            exchange.sendResponseHeaders(200, payload.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(payload);
            }
            exchange.close();
        });
        server.start();

        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/plain.bin";
            DownloadEngine engine = new DownloadEngine();
            engine.startDownload(url, tempDir, 8);
            engine.awaitCurrentPhase();

            DownloadProgressSnapshot snap = engine.getSnapshot();
            assertEquals(DownloadStatus.COMPLETED, snap.status());
            assertEquals(1, snap.segments().size());
            assertEquals(payload.length, Files.size(engine.getTargetFile()));
        } finally {
            server.stop(0);
        }
    }
}
