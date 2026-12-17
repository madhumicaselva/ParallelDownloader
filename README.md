# Mini IDM — Multi-Threaded Download Manager

A JavaFX desktop download manager demonstrating parallel HTTP `Range` downloading, simultaneous color-coded segment progress bars, live throughput charts, graceful pause/resume, and a side-by-side **1-Thread vs. 8-Thread** benchmark.

## Quick Start (Clone & Run)

Only **JDK 17+** is required — **Maven and JavaFX are handled automatically** via the bundled Maven Wrapper (`mvnw` / `mvnw.cmd`).

```bash
git clone <your-repo-url>
cd lakshyaJava
```

### Windows
Double-click **`run.bat`** or run from PowerShell / Command Prompt:
```powershell
.\run.bat
```
Or run directly with the Maven Wrapper:
```powershell
.\mvnw.cmd javafx:run
```

### macOS / Linux
```bash
./run.sh
```
Or run directly with the Maven Wrapper:
```bash
./mvnw javafx:run
```

> **Quick Demo Tip:** Inside the app, click **Use Demo URL (12 MB)** to start the embedded local HTTP server automatically, then click **Download** (or switch to the **Benchmark: 1 Thread vs. 8 Threads** tab and click **Run 1 vs 8 Benchmark**).

## Features

- **8–16 Color-Coded Parallel Segments**: Splits any range-capable HTTP/HTTPS file into 8–16 byte ranges that fill up simultaneously in a custom segmented progress bar and per-thread worker grid.
- **Live Throughput Graph**: Real-time JavaFX `AreaChart` displaying aggregate download speed (MB/s), peak speed, elapsed time, and active thread count.
- **Graceful Pause & Resume**: Interrupts active worker threads, aborts blocked HTTP streams cleanly, flushes `RandomAccessFile` handles, and resumes incomplete segments from their exact byte offsets using `Range: bytes=<offset>-<end>`.
- **Side-by-Side 1 vs. 8 Thread Benchmark**: Compares a 1-thread baseline against an 8-thread parallel download on the same URL with side-by-side progress bars, speed curves (`LineChart`), and speedup summary.
- **Built-in Local Demo HTTP Server**: Includes an embedded `HttpServer` (`LocalDemoServer`) serving a 12 MB test file with `Accept-Ranges: bytes` and per-connection bandwidth throttling (~550 KB/s per connection) so you can demonstrate multi-threaded speedups offline anytime.

## Concurrency Architecture

| Component | Role |
|---|---|
| `ExecutorService` (`Executors.newFixedThreadPool`) | Manages the fixed pool of segment worker threads per download/resume batch (`DownloadEngine`). |
| `RandomAccessFile` | Pre-allocates the `.part` file (`setLength`) and lets each `SegmentDownloadTask` seek directly to its disjoint byte offset (`raf.seek(currentOffset)`) for lock-free parallel writes. |
| `CountDownLatch` | Coordinates completion of all active segment workers (`latch.await()`) before finalizing the `.part` file to its target filename. |
| Graceful Interruption | On `pause()`, cancels worker `Future`s with `mayInterruptIfRunning = true`, disconnects active HTTP streams, checks `Thread.currentThread().isInterrupted()` inside the read/write loop, and preserves each segment's `AtomicLong` byte offset. |

## Build Fat JAR & Run Tests

Run unit tests (no Maven install needed):
```powershell
.\mvnw.cmd test        # Windows
./mvnw test            # macOS / Linux
```

Build a self-contained runnable JAR (`target/mini-idm-1.0.0.jar` with JavaFX bundled for your OS):
```powershell
.\mvnw.cmd package     # Windows
./mvnw package         # macOS / Linux
java -jar target/mini-idm-1.0.0.jar
```

## Project Structure

```text
mvnw / mvnw.cmd / .mvn/wrapper/          # Zero-install Maven Wrapper
run.bat / run.sh                         # One-command OS launchers (checks JDK 17+)
pom.xml                                  # Maven + JavaFX 21 + Shade fat-JAR config
src/
├── main/
│   ├── java/com/miniidm/
│   │   ├── App.java                     # JavaFX Application entry point
│   │   ├── Launcher.java                # Fat-JAR / IDE launcher wrapper
│   │   ├── core/
│   │   │   ├── DownloadEngine.java      # ExecutorService & CountDownLatch coordinator
│   │   │   ├── SegmentDownloadTask.java # Byte-range worker using RandomAccessFile
│   │   │   ├── HttpMetadataResolver.java# HEAD / Range=0-0 metadata & redirect probe
│   │   │   ├── LocalDemoServer.java     # Embedded HTTP/1.1 Range demo server
│   │   │   └── BenchmarkRunner.java     # 1-thread vs 8-thread benchmark orchestrator
│   │   ├── model/
│   │   │   ├── DownloadMetadata.java
│   │   │   ├── DownloadProgressSnapshot.java
│   │   │   ├── DownloadSegment.java
│   │   │   ├── DownloadStatus.java
│   │   │   └── SegmentState.java
│   │   ├── ui/
│   │   │   ├── DownloaderPane.java      # Main downloader UI & live AreaChart
│   │   │   ├── BenchmarkPane.java       # Side-by-side 1 vs 8 benchmark UI & LineChart
│   │   │   └── SegmentedProgressBar.java# 8–16 color-coded segment progress bar
│   │   └── util/
│   │       └── FormatUtils.java
│   └── resources/styles/dark-theme.css
└── test/
    └── java/com/miniidm/core/
        └── DownloadEngineTest.java      # JUnit 5 tests for parallel writes & pause/resume
```
