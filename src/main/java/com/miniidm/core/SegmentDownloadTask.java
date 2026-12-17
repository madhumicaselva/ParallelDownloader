package com.miniidm.core;

import com.miniidm.model.DownloadSegment;
import com.miniidm.model.SegmentState;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URL;
import java.nio.channels.ClosedByInterruptException;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Worker Runnable responsible for downloading one byte-range segment via HTTP Range requests
 * and writing directly at its offset using {@link RandomAccessFile}.
 */
public class SegmentDownloadTask implements Runnable {

    private static final int BUFFER_SIZE = 16 * 1024;
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 4_000;
    private static final String USER_AGENT = "MiniIDM/1.0 (JavaFX Multi-Threaded Downloader)";

    private final String urlString;
    private final Path partFile;
    private final DownloadSegment segment;
    private final boolean rangeSupported;
    private final AtomicBoolean pauseRequested;
    private final AtomicBoolean cancelRequested;
    private final CountDownLatch latch;
    private final AtomicLong windowBytesCounter;
    private final Consumer<Throwable> errorCallback;

    private volatile HttpURLConnection activeConnection;
    private volatile InputStream activeStream;

    public SegmentDownloadTask(
            String urlString,
            Path partFile,
            DownloadSegment segment,
            boolean rangeSupported,
            AtomicBoolean pauseRequested,
            AtomicBoolean cancelRequested,
            CountDownLatch latch,
            AtomicLong windowBytesCounter,
            Consumer<Throwable> errorCallback
    ) {
        this.urlString = urlString;
        this.partFile = partFile;
        this.segment = segment;
        this.rangeSupported = rangeSupported;
        this.pauseRequested = pauseRequested;
        this.cancelRequested = cancelRequested;
        this.latch = latch;
        this.windowBytesCounter = windowBytesCounter;
        this.errorCallback = errorCallback;
    }

    /**
     * Aborts the underlying HTTP stream so blocked socket reads unblock immediately during pause/cancel.
     */
    public void abortConnection() {
        InputStream stream = activeStream;
        if (stream != null) {
            try {
                stream.close();
            } catch (IOException ignored) {
            }
        }
        HttpURLConnection conn = activeConnection;
        if (conn != null) {
            conn.disconnect();
        }
    }

    @Override
    public void run() {
        long speedSampleBytes = 0L;
        long speedSampleStartNs = System.nanoTime();

        try {
            if (rangeSupported && segment.isComplete()) {
                segment.setState(SegmentState.COMPLETED);
                segment.setCurrentSpeedBytesPerSec(0L);
                return;
            }
            if (shouldStop()) {
                markStoppedState();
                return;
            }

            long currentOffset = segment.getCurrentOffset();
            URL url = URI.create(urlString).toURL();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            this.activeConnection = conn;
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "identity");

            if (rangeSupported) {
                conn.setRequestProperty("Range", "bytes=" + currentOffset + "-" + segment.getEndByte());
            }

            int responseCode = conn.getResponseCode();
            if (rangeSupported && responseCode != HttpURLConnection.HTTP_PARTIAL) {
                if (responseCode == HttpURLConnection.HTTP_OK && currentOffset == 0 && segment.getIndex() == 0) {
                    // Acceptable fallback only if single-segment starting at 0
                } else {
                    throw new IOException("Server returned HTTP " + responseCode + " for Range request on segment #" + segment.getIndex());
                }
            } else if (!rangeSupported && (responseCode < 200 || responseCode >= 300)) {
                throw new IOException("Server returned HTTP " + responseCode);
            }

            segment.setState(SegmentState.DOWNLOADING);
            byte[] buffer = new byte[BUFFER_SIZE];

            try (InputStream in = conn.getInputStream();
                 RandomAccessFile raf = new RandomAccessFile(partFile.toFile(), "rw")) {
                this.activeStream = in;
                raf.seek(currentOffset);

                while (true) {
                    if (shouldStop()) {
                        markStoppedState();
                        return;
                    }

                    int bytesRead;
                    try {
                        bytesRead = in.read(buffer);
                    } catch (SocketTimeoutException timeout) {
                        if (shouldStop()) {
                            markStoppedState();
                            return;
                        }
                        continue;
                    }

                    if (bytesRead == -1) {
                        break;
                    }

                    if (shouldStop()) {
                        markStoppedState();
                        return;
                    }

                    int bytesToWrite = bytesRead;
                    if (rangeSupported) {
                        long remaining = segment.getRemainingBytes();
                        if (remaining <= 0) {
                            break;
                        }
                        bytesToWrite = (int) Math.min(bytesRead, remaining);
                    }

                    raf.write(buffer, 0, bytesToWrite);
                    segment.addDownloadedBytes(bytesToWrite);
                    windowBytesCounter.addAndGet(bytesToWrite);
                    speedSampleBytes += bytesToWrite;

                    long nowNs = System.nanoTime();
                    long deltaNs = nowNs - speedSampleStartNs;
                    if (deltaNs >= 200_000_000L) { // update per-segment throughput every 200ms
                        long bps = (long) (speedSampleBytes * 1_000_000_000.0 / deltaNs);
                        segment.setCurrentSpeedBytesPerSec(bps);
                        speedSampleBytes = 0L;
                        speedSampleStartNs = nowNs;
                    }

                    if (rangeSupported && segment.isComplete()) {
                        break;
                    }
                }
            }

            if (shouldStop()) {
                markStoppedState();
            } else if (!rangeSupported || segment.isComplete()) {
                segment.setState(SegmentState.COMPLETED);
                segment.setCurrentSpeedBytesPerSec(0L);
            } else {
                throw new IOException("Segment #" + segment.getIndex() + " ended prematurely with "
                        + segment.getRemainingBytes() + " bytes remaining");
            }
        } catch (InterruptedIOException | ClosedByInterruptException interrupted) {
            if (shouldStop()) {
                markStoppedState();
            } else {
                segment.setState(SegmentState.ERROR);
                segment.setCurrentSpeedBytesPerSec(0L);
                errorCallback.accept(interrupted);
            }
        } catch (Throwable ex) {
            if (shouldStop()) {
                markStoppedState();
            } else {
                segment.setState(SegmentState.ERROR);
                segment.setCurrentSpeedBytesPerSec(0L);
                errorCallback.accept(ex);
            }
        } finally {
            this.activeStream = null;
            HttpURLConnection conn = this.activeConnection;
            this.activeConnection = null;
            if (conn != null) {
                conn.disconnect();
            }
            latch.countDown();
        }
    }

    private boolean shouldStop() {
        return pauseRequested.get() || cancelRequested.get() || Thread.currentThread().isInterrupted();
    }

    private void markStoppedState() {
        segment.setCurrentSpeedBytesPerSec(0L);
        if (segment.isComplete()) {
            segment.setState(SegmentState.COMPLETED);
        } else {
            segment.setState(SegmentState.PAUSED);
        }
    }
}
