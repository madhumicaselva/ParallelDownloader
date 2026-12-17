package com.miniidm.core;

import com.miniidm.model.DownloadProgressSnapshot;
import com.miniidm.model.DownloadStatus;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs a controlled 1-thread vs. 8-thread download benchmark sequentially against the same URL
 * so both runs have uncontested bandwidth while updating side-by-side live telemetry.
 */
public class BenchmarkRunner {

    private final DownloadEngine singleThreadEngine = new DownloadEngine();
    private final DownloadEngine multiThreadEngine = new DownloadEngine();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicBoolean cancelRequested = new AtomicBoolean(false);

    private volatile String statusMessage = "Ready to benchmark 1 Thread vs. 8 Threads.";
    private volatile int activePhase = 0; // 0 = idle, 1 = 1-thread running, 2 = 8-thread running, 3 = finished
    private volatile Thread runnerThread;

    public synchronized void startBenchmark(String url, Path benchmarkTempDir) {
        if (running.get()) {
            return;
        }
        running.set(true);
        cancelRequested.set(false);
        activePhase = 1;
        statusMessage = "Phase 1/2: Running 1-Thread baseline download...";

        Thread thread = new Thread(() -> {
            Path dir1 = benchmarkTempDir.resolve("bench-1t-" + System.currentTimeMillis());
            Path dir8 = benchmarkTempDir.resolve("bench-8t-" + System.currentTimeMillis());
            try {
                Files.createDirectories(dir1);
                Files.createDirectories(dir8);

                singleThreadEngine.startDownload(url, dir1, 1);
                singleThreadEngine.awaitCurrentPhase();
                if (cancelRequested.get()) {
                    statusMessage = "Benchmark cancelled.";
                    activePhase = 0;
                    return;
                }

                DownloadProgressSnapshot singleSnap = singleThreadEngine.getSnapshot();
                if (singleSnap.status() != DownloadStatus.COMPLETED) {
                    statusMessage = "1-Thread phase stopped: " + singleSnap.statusMessage();
                    activePhase = 0;
                    return;
                }

                activePhase = 2;
                statusMessage = "Phase 2/2: Running 8-Thread parallel download...";
                multiThreadEngine.startDownload(url, dir8, 8);
                multiThreadEngine.awaitCurrentPhase();
                if (cancelRequested.get()) {
                    statusMessage = "Benchmark cancelled.";
                    activePhase = 0;
                    return;
                }

                DownloadProgressSnapshot multiSnap = multiThreadEngine.getSnapshot();
                if (multiSnap.status() == DownloadStatus.COMPLETED) {
                    activePhase = 3;
                    double speedup = multiSnap.elapsedMillis() > 0
                            ? (double) singleSnap.elapsedMillis() / multiSnap.elapsedMillis()
                            : 1.0;
                    statusMessage = String.format("Benchmark complete! 8 Threads finished %.2fx faster than 1 Thread.", speedup);
                } else {
                    statusMessage = "8-Thread phase stopped: " + multiSnap.statusMessage();
                    activePhase = 0;
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                statusMessage = "Benchmark interrupted.";
                activePhase = 0;
            } catch (IOException ex) {
                statusMessage = "Benchmark error: " + ex.getMessage();
                activePhase = 0;
            } finally {
                deleteDirectoryQuietly(dir1);
                deleteDirectoryQuietly(dir8);
                running.set(false);
            }
        }, "mini-idm-benchmark");
        thread.setDaemon(true);
        this.runnerThread = thread;
        thread.start();
    }

    public synchronized void cancelBenchmark() {
        cancelRequested.set(true);
        singleThreadEngine.cancel();
        multiThreadEngine.cancel();
        if (runnerThread != null) {
            runnerThread.interrupt();
        }
        running.set(false);
        activePhase = 0;
        statusMessage = "Benchmark cancelled.";
    }

    public boolean isRunning() {
        return running.get();
    }

    public int getActivePhase() {
        return activePhase;
    }

    public String getStatusMessage() {
        return statusMessage;
    }

    public DownloadProgressSnapshot getSingleThreadSnapshot() {
        return singleThreadEngine.getSnapshot();
    }

    public DownloadProgressSnapshot getMultiThreadSnapshot() {
        return multiThreadEngine.getSnapshot();
    }

    private static void deleteDirectoryQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (var stream = Files.walk(dir)) {
            stream.sorted((a, b) -> b.compareTo(a))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                        }
                    });
        } catch (IOException ignored) {
        }
    }
}
