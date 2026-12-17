package com.miniidm.core;

import com.miniidm.model.DownloadMetadata;
import com.miniidm.model.DownloadProgressSnapshot;
import com.miniidm.model.DownloadProgressSnapshot.SegmentSnapshot;
import com.miniidm.model.DownloadSegment;
import com.miniidm.model.DownloadStatus;
import com.miniidm.model.SegmentState;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Coordinates multi-threaded downloads using {@link ExecutorService}, {@link RandomAccessFile},
 * {@link CountDownLatch}, and graceful thread interruption for Pause / Resume.
 */
public class DownloadEngine {

    private final HttpMetadataResolver metadataResolver;

    private volatile DownloadStatus status = DownloadStatus.IDLE;
    private volatile String statusMessage = "Paste a URL or start the local demo server to begin.";
    private volatile DownloadMetadata metadata;
    private volatile Path targetFile;
    private volatile Path partFile;
    private volatile int configuredThreadCount = 8;

    private final List<DownloadSegment> segments = new CopyOnWriteArrayList<>();
    private final List<SegmentDownloadTask> activeTasks = new CopyOnWriteArrayList<>();
    private final List<Future<?>> activeFutures = new CopyOnWriteArrayList<>();

    private volatile AtomicBoolean pauseRequested = new AtomicBoolean(false);
    private volatile AtomicBoolean cancelRequested = new AtomicBoolean(false);
    private final AtomicLong windowBytesCounter = new AtomicLong(0L);
    private final AtomicReference<Throwable> firstError = new AtomicReference<>(null);

    private volatile ExecutorService workerPool;
    private volatile Thread coordinatorThread;
    private volatile CountDownLatch phaseDoneLatch = new CountDownLatch(0);

    // Telemetry timing (excludes paused intervals)
    private volatile long accumulatedElapsedMs = 0L;
    private volatile long phaseStartNs = 0L;
    private volatile long lastSpeedSampleNs = 0L;
    private volatile double lastInstantSpeedBps = 0.0;
    private volatile double peakSpeedBps = 0.0;

    public DownloadEngine() {
        this(new HttpMetadataResolver());
    }

    public DownloadEngine(HttpMetadataResolver metadataResolver) {
        this.metadataResolver = metadataResolver;
    }

    public synchronized void startDownload(String url, Path outputDirectory, int requestedSegments) {
        stopInternalForRestart();

        this.configuredThreadCount = Math.max(1, Math.min(16, requestedSegments));
        this.status = DownloadStatus.PROBING;
        this.statusMessage = "Probing remote server headers and byte-range support...";
        this.segments.clear();
        this.firstError.set(null);
        AtomicBoolean sessionPause = new AtomicBoolean(false);
        AtomicBoolean sessionCancel = new AtomicBoolean(false);
        CountDownLatch phaseLatch = new CountDownLatch(1);
        this.pauseRequested = sessionPause;
        this.cancelRequested = sessionCancel;
        this.phaseDoneLatch = phaseLatch;
        this.windowBytesCounter.set(0L);
        this.accumulatedElapsedMs = 0L;
        this.phaseStartNs = 0L;
        this.lastSpeedSampleNs = System.nanoTime();
        this.lastInstantSpeedBps = 0.0;
        this.peakSpeedBps = 0.0;

        Thread starter = new Thread(() -> {
            try {
                Files.createDirectories(outputDirectory);
                DownloadMetadata meta = metadataResolver.resolve(url);
                if (sessionCancel.get()) {
                    phaseLatch.countDown();
                    return;
                }

                this.metadata = meta;
                Path finalDestination = resolveUniquePath(outputDirectory, meta.fileName());
                this.targetFile = finalDestination;
                this.partFile = outputDirectory.resolve(finalDestination.getFileName() + ".part");

                int actualSegments = meta.canSegment() ? configuredThreadCount : 1;
                buildSegments(meta, actualSegments);

                if (meta.contentLength() > 0) {
                    try (RandomAccessFile raf = new RandomAccessFile(partFile.toFile(), "rw")) {
                        raf.setLength(meta.contentLength());
                    }
                } else {
                    Files.deleteIfExists(partFile);
                    Files.createFile(partFile);
                }

                if (!sessionCancel.get()) {
                    launchWorkerBatch(sessionPause, sessionCancel, phaseLatch);
                } else {
                    phaseLatch.countDown();
                }
            } catch (Throwable ex) {
                if (!sessionCancel.get()) {
                    this.status = DownloadStatus.ERROR;
                    this.statusMessage = "Failed to start: " + ex.getMessage();
                }
                phaseLatch.countDown();
            }
        }, "mini-idm-starter");
        starter.setDaemon(true);
        starter.start();
    }

    public synchronized void pause() {
        if (status != DownloadStatus.DOWNLOADING && status != DownloadStatus.PROBING) {
            return;
        }
        if (pauseRequested.getAndSet(true)) {
            return;
        }

        this.statusMessage = "Pausing active worker threads gracefully...";
        freezeElapsedClock();

        for (SegmentDownloadTask task : activeTasks) {
            task.abortConnection();
        }
        for (Future<?> future : activeFutures) {
            future.cancel(true);
        }
        ExecutorService pool = this.workerPool;
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    public synchronized void resume() {
        if (status != DownloadStatus.PAUSED || metadata == null) {
            return;
        }
        if (!metadata.canSegment()) {
            // Non-range servers cannot resume mid-stream; restart from 0
            segments.clear();
            buildSegments(metadata, 1);
            this.accumulatedElapsedMs = 0L;
        }
        this.pauseRequested = new AtomicBoolean(false);
        this.cancelRequested = new AtomicBoolean(false);
        CountDownLatch phaseLatch = new CountDownLatch(1);
        this.phaseDoneLatch = phaseLatch;
        this.firstError.set(null);
        this.windowBytesCounter.set(0L);
        this.lastSpeedSampleNs = System.nanoTime();
        this.lastInstantSpeedBps = 0.0;

        launchWorkerBatch(this.pauseRequested, this.cancelRequested, phaseLatch);
    }

    public synchronized void cancel() {
        cancelRequested.set(true);
        pauseRequested.set(false);
        freezeElapsedClock();

        for (SegmentDownloadTask task : activeTasks) {
            task.abortConnection();
        }
        for (Future<?> future : activeFutures) {
            future.cancel(true);
        }
        ExecutorService pool = this.workerPool;
        if (pool != null) {
            pool.shutdownNow();
        }

        this.status = DownloadStatus.CANCELLED;
        this.statusMessage = "Download cancelled.";
        cleanupPartFileQuietly();
        phaseDoneLatch.countDown();
    }

    /**
     * Blocks the calling thread until the active download reaches a terminal state
     * (COMPLETED, CANCELLED, ERROR) or is PAUSED. Primarily useful for benchmark runs & tests.
     */
    public void awaitCurrentPhase() throws InterruptedException {
        phaseDoneLatch.await();
    }

    public DownloadProgressSnapshot getSnapshot() {
        DownloadMetadata meta = this.metadata;
        long totalBytes = meta != null ? meta.contentLength() : -1L;
        boolean ranged = meta != null && meta.rangeSupported();
        String fileName = meta != null ? meta.fileName() : "";

        long downloaded = 0L;
        int activeCount = 0;
        List<SegmentSnapshot> segSnapshots = new ArrayList<>(segments.size());

        for (DownloadSegment seg : segments) {
            long segDown = seg.getDownloadedBytes();
            downloaded += segDown;
            if (seg.getState() == SegmentState.DOWNLOADING) {
                activeCount++;
            }
            segSnapshots.add(new SegmentSnapshot(
                    seg.getIndex(),
                    seg.getStartByte(),
                    seg.getEndByte(),
                    segDown,
                    seg.getTotalBytes(),
                    seg.getProgress(),
                    seg.getCurrentSpeedBytesPerSec(),
                    seg.getState(),
                    seg.getColorHex()
            ));
        }

        long elapsedMs = getElapsedMillis();
        double instantSpeed = sampleInstantSpeedBps();
        double avgSpeed = (elapsedMs > 0 && downloaded > 0)
                ? (downloaded * 1000.0 / elapsedMs)
                : 0.0;

        return new DownloadProgressSnapshot(
                status,
                fileName,
                totalBytes,
                downloaded,
                instantSpeed,
                avgSpeed,
                peakSpeedBps,
                elapsedMs,
                activeCount,
                ranged,
                statusMessage,
                Collections.unmodifiableList(segSnapshots)
        );
    }

    public Path getTargetFile() {
        return targetFile;
    }

    public DownloadStatus getStatus() {
        return status;
    }

    private void buildSegments(DownloadMetadata meta, int segmentCount) {
        long total = meta.contentLength();
        if (!meta.canSegment() || total <= 0 || segmentCount <= 1) {
            long end = total > 0 ? total - 1 : -1;
            segments.add(new DownloadSegment(0, 0, end));
            return;
        }

        int effectiveCount = (int) Math.min(segmentCount, total);
        long baseChunk = total / effectiveCount;
        long remainder = total % effectiveCount;
        long cursor = 0L;

        for (int i = 0; i < effectiveCount; i++) {
            long size = baseChunk + (i < remainder ? 1L : 0L);
            long start = cursor;
            long end = start + size - 1L;
            segments.add(new DownloadSegment(i, start, end));
            cursor = end + 1L;
        }
    }

    private synchronized void launchWorkerBatch(
            AtomicBoolean sessionPause,
            AtomicBoolean sessionCancel,
            CountDownLatch phaseLatch
    ) {
        DownloadMetadata meta = this.metadata;
        List<DownloadSegment> pending = new ArrayList<>();
        for (DownloadSegment seg : segments) {
            if (!meta.canSegment() || !seg.isComplete()) {
                seg.setState(SegmentState.PENDING);
                pending.add(seg);
            } else {
                seg.setState(SegmentState.COMPLETED);
            }
        }

        if (pending.isEmpty()) {
            finalizeCompletedFile();
            phaseLatch.countDown();
            return;
        }

        this.activeTasks.clear();
        this.activeFutures.clear();
        this.status = DownloadStatus.DOWNLOADING;
        this.phaseStartNs = System.nanoTime();
        this.lastSpeedSampleNs = System.nanoTime();
        this.statusMessage = meta.canSegment()
                ? "Downloading across " + pending.size() + " parallel byte-range threads..."
                : "Server does not advertise Range support; downloading with 1 stream...";

        CountDownLatch latch = new CountDownLatch(pending.size());
        ExecutorService pool = Executors.newFixedThreadPool(pending.size(), r -> {
            Thread t = new Thread(r, "mini-idm-worker");
            t.setDaemon(true);
            return t;
        });
        this.workerPool = pool;

        for (DownloadSegment seg : pending) {
            SegmentDownloadTask task = new SegmentDownloadTask(
                    meta.url(),
                    partFile,
                    seg,
                    meta.canSegment(),
                    sessionPause,
                    sessionCancel,
                    latch,
                    windowBytesCounter,
                    err -> firstError.compareAndSet(null, err)
            );
            activeTasks.add(task);
            activeFutures.add(pool.submit(task));
        }

        Thread coordinator = new Thread(
                () -> awaitBatchCompletion(latch, pool, sessionPause, sessionCancel, phaseLatch),
                "mini-idm-coordinator"
        );
        coordinator.setDaemon(true);
        this.coordinatorThread = coordinator;
        coordinator.start();
    }

    private void awaitBatchCompletion(
            CountDownLatch latch,
            ExecutorService pool,
            AtomicBoolean sessionPause,
            AtomicBoolean sessionCancel,
            CountDownLatch phaseLatch
    ) {
        try {
            latch.await();
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdown();
            try {
                pool.awaitTermination(2, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }

        try {
            if (sessionCancel.get()) {
                return;
            }

            freezeElapsedClock();
            lastInstantSpeedBps = 0.0;

            if (sessionPause.get()) {
                status = DownloadStatus.PAUSED;
                long doneCount = segments.stream().filter(DownloadSegment::isComplete).count();
                statusMessage = String.format("Paused (%d/%d segments complete). Ready to resume from exact offsets.",
                        doneCount, segments.size());
                return;
            }

            Throwable error = firstError.get();
            if (error != null) {
                status = DownloadStatus.ERROR;
                statusMessage = "Error: " + error.getMessage();
                return;
            }

            finalizeCompletedFile();
        } finally {
            phaseLatch.countDown();
        }
    }

    private void finalizeCompletedFile() {
        try {
            if (partFile != null && targetFile != null && Files.exists(partFile)) {
                Files.move(partFile, targetFile, StandardCopyOption.REPLACE_EXISTING);
            }
            status = DownloadStatus.COMPLETED;
            statusMessage = "Completed: " + (targetFile != null ? targetFile.toAbsolutePath() : "");
        } catch (IOException ex) {
            status = DownloadStatus.ERROR;
            statusMessage = "Failed to finalize output file: " + ex.getMessage();
        }
    }

    private void stopInternalForRestart() {
        cancelRequested.set(true);
        for (SegmentDownloadTask task : activeTasks) {
            task.abortConnection();
        }
        for (Future<?> future : activeFutures) {
            future.cancel(true);
        }
        ExecutorService pool = this.workerPool;
        if (pool != null) {
            pool.shutdownNow();
        }
        activeTasks.clear();
        activeFutures.clear();
        phaseDoneLatch.countDown();
    }

    private synchronized void freezeElapsedClock() {
        if (phaseStartNs > 0L) {
            long deltaMs = (System.nanoTime() - phaseStartNs) / 1_000_000L;
            accumulatedElapsedMs += Math.max(0L, deltaMs);
            phaseStartNs = 0L;
        }
    }

    private long getElapsedMillis() {
        long start = phaseStartNs;
        if (status == DownloadStatus.DOWNLOADING && start > 0L) {
            return accumulatedElapsedMs + Math.max(0L, (System.nanoTime() - start) / 1_000_000L);
        }
        return accumulatedElapsedMs;
    }

    private synchronized double sampleInstantSpeedBps() {
        if (status != DownloadStatus.DOWNLOADING) {
            lastInstantSpeedBps = 0.0;
            windowBytesCounter.set(0L);
            lastSpeedSampleNs = System.nanoTime();
            return 0.0;
        }
        long now = System.nanoTime();
        long elapsedNs = now - lastSpeedSampleNs;
        if (elapsedNs >= 180_000_000L) {
            long bytes = windowBytesCounter.getAndSet(0L);
            double instant = bytes * 1_000_000_000.0 / elapsedNs;
            // Light exponential smoothing keeps the live chart crisp without hiding real spikes
            lastInstantSpeedBps = lastInstantSpeedBps == 0.0
                    ? instant
                    : (0.65 * instant + 0.35 * lastInstantSpeedBps);
            if (lastInstantSpeedBps > peakSpeedBps) {
                peakSpeedBps = lastInstantSpeedBps;
            }
            lastSpeedSampleNs = now;
        }
        return lastInstantSpeedBps;
    }

    private void cleanupPartFileQuietly() {
        if (partFile != null) {
            try {
                Files.deleteIfExists(partFile);
            } catch (IOException ignored) {
            }
        }
    }

    private static Path resolveUniquePath(Path directory, String fileName) {
        Path candidate = directory.resolve(fileName);
        if (!Files.exists(candidate)) {
            return candidate;
        }
        int dot = fileName.lastIndexOf('.');
        String base = dot > 0 ? fileName.substring(0, dot) : fileName;
        String ext = dot > 0 ? fileName.substring(dot) : "";
        for (int i = 1; i < 10_000; i++) {
            Path alt = directory.resolve(base + " (" + i + ")" + ext);
            if (!Files.exists(alt)) {
                return alt;
            }
        }
        return directory.resolve(System.currentTimeMillis() + "_" + fileName);
    }
}
