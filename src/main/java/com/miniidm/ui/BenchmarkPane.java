package com.miniidm.ui;

import com.miniidm.core.BenchmarkRunner;
import com.miniidm.core.LocalDemoServer;
import com.miniidm.model.DownloadProgressSnapshot;
import com.miniidm.model.DownloadStatus;
import com.miniidm.util.FormatUtils;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.chart.LineChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Side-by-side benchmark workspace comparing 1-thread vs. 8-thread download throughput and completion time.
 */
public class BenchmarkPane extends VBox {

    private final LocalDemoServer demoServer;
    private final BenchmarkRunner runner = new BenchmarkRunner();

    private final TextField urlField = new TextField();
    private final Button useDemoBtn = new Button("Use Demo URL (12 MB)");
    private final Button runBtn = new Button("Run 1 vs 8 Benchmark");
    private final Button cancelBtn = new Button("Cancel");
    private final Label statusLabel = new Label("Compare 1-Thread baseline vs. 8-Thread parallel download on the same file.");
    private final Label speedupBanner = new Label("Run a benchmark to measure the multi-threading speedup.");

    // Left lane (1 thread)
    private final SegmentedProgressBar bar1T = new SegmentedProgressBar(22);
    private final Label pct1T = new Label("0.0%");
    private final Label time1T = new Label("--");
    private final Label avg1T = new Label("--");
    private final Label peak1T = new Label("--");
    private final Label state1T = new Label("Idle");

    // Right lane (8 threads)
    private final SegmentedProgressBar bar8T = new SegmentedProgressBar(22);
    private final Label pct8T = new Label("0.0%");
    private final Label time8T = new Label("--");
    private final Label avg8T = new Label("--");
    private final Label peak8T = new Label("--");
    private final Label state8T = new Label("Idle");

    private final NumberAxis xAxis = new NumberAxis();
    private final NumberAxis yAxis = new NumberAxis();
    private final LineChart<Number, Number> comparisonChart = new LineChart<>(xAxis, yAxis);
    private final XYChart.Series<Number, Number> series1T = new XYChart.Series<>();
    private final XYChart.Series<Number, Number> series8T = new XYChart.Series<>();

    private final Timeline uiPoller;
    private long lastSample1Ms = -1L;
    private long lastSample8Ms = -1L;

    public BenchmarkPane(LocalDemoServer demoServer) {
        this.demoServer = demoServer;

        setSpacing(14);
        setPadding(new Insets(16));

        bar1T.renderPlaceholder(1);
        bar8T.renderPlaceholder(8);

        getChildren().addAll(
                buildControlCard(),
                buildSideBySideCards(),
                speedupBanner,
                buildChartCard()
        );

        speedupBanner.getStyleClass().add("speedup-banner");
        speedupBanner.setMaxWidth(Double.MAX_VALUE);

        wireActions();

        uiPoller = new Timeline(new KeyFrame(Duration.millis(120), e -> refreshUi()));
        uiPoller.setCycleCount(Timeline.INDEFINITE);
        uiPoller.play();
    }

    public void setUrlIfEmpty(String url) {
        if (urlField.getText() == null || urlField.getText().isBlank()) {
            urlField.setText(url);
        }
    }

    private VBox buildControlCard() {
        VBox card = new VBox(10);
        card.getStyleClass().add("card");

        urlField.setPromptText("Paste HTTP/HTTPS URL to benchmark 1 thread vs. 8 threads...");
        HBox.setHgrow(urlField, Priority.ALWAYS);

        runBtn.getStyleClass().add("btn-primary");
        cancelBtn.getStyleClass().add("btn-danger");
        cancelBtn.setDisable(true);

        HBox row = new HBox(10, urlField, useDemoBtn, runBtn, cancelBtn);
        row.setAlignment(Pos.CENTER_LEFT);

        statusLabel.getStyleClass().add("status-banner");

        card.getChildren().addAll(row, statusLabel);
        return card;
    }

    private HBox buildSideBySideCards() {
        VBox left = buildLaneCard(
                "1 Thread (Sequential Stream)",
                "#F59E0B",
                bar1T,
                pct1T,
                time1T,
                avg1T,
                peak1T,
                state1T
        );
        VBox right = buildLaneCard(
                "8 Threads (Parallel Byte-Range)",
                "#38BDF8",
                bar8T,
                pct8T,
                time8T,
                avg8T,
                peak8T,
                state8T
        );
        HBox.setHgrow(left, Priority.ALWAYS);
        HBox.setHgrow(right, Priority.ALWAYS);

        HBox box = new HBox(14, left, right);
        box.setFillHeight(true);
        return box;
    }

    private VBox buildLaneCard(
            String titleText,
            String accentHex,
            SegmentedProgressBar bar,
            Label pctLbl,
            Label timeLbl,
            Label avgLbl,
            Label peakLbl,
            Label stateLbl
    ) {
        VBox card = new VBox(10);
        card.getStyleClass().add("card");

        Label title = new Label(titleText);
        title.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-text-fill: " + accentHex + ";");

        stateLbl.getStyleClass().add("muted-text");
        HBox header = new HBox(10, title, stateLbl);
        header.setAlignment(Pos.CENTER_LEFT);

        HBox stats = new HBox(
                10,
                miniStat("Progress", pctLbl),
                miniStat("Elapsed", timeLbl),
                miniStat("Avg Speed", avgLbl),
                miniStat("Peak Speed", peakLbl)
        );

        card.getChildren().addAll(header, bar, stats);
        return card;
    }

    private VBox miniStat(String label, Label valueLabel) {
        VBox box = new VBox(3);
        box.getStyleClass().add("kpi-card");
        HBox.setHgrow(box, Priority.ALWAYS);

        Label l = new Label(label);
        l.getStyleClass().add("kpi-label");
        valueLabel.setStyle("-fx-font-size: 14px; -fx-font-weight: bold; -fx-text-fill: #F8FAFC;");
        box.getChildren().addAll(l, valueLabel);
        return box;
    }

    private VBox buildChartCard() {
        VBox card = new VBox(8);
        card.getStyleClass().add("card");
        VBox.setVgrow(card, Priority.ALWAYS);

        Label title = new Label("Side-by-Side Speed Curve (1 Thread vs. 8 Threads)");
        title.getStyleClass().add("section-title");

        xAxis.setLabel("Elapsed Time (s)");
        xAxis.setAutoRanging(true);
        yAxis.setLabel("Throughput (MB/s)");
        yAxis.setAutoRanging(true);
        yAxis.setForceZeroInRange(true);

        series1T.setName("1 Thread");
        series8T.setName("8 Threads");
        comparisonChart.getData().add(series1T);
        comparisonChart.getData().add(series8T);
        comparisonChart.setCreateSymbols(false);
        comparisonChart.setAnimated(false);
        comparisonChart.setPrefHeight(250);
        VBox.setVgrow(comparisonChart, Priority.ALWAYS);

        card.getChildren().addAll(title, comparisonChart);
        return card;
    }

    private void wireActions() {
        useDemoBtn.setOnAction(e -> {
            try {
                if (!demoServer.isRunning()) {
                    demoServer.start();
                }
                urlField.setText(demoServer.getDemoUrl());
            } catch (IOException ex) {
                statusLabel.setText("Failed to start demo server: " + ex.getMessage());
            }
        });

        runBtn.setOnAction(e -> {
            String url = urlField.getText() != null ? urlField.getText().trim() : "";
            if (url.isEmpty()) {
                statusLabel.setText("Enter a URL or click 'Use Demo URL' first.");
                return;
            }
            series1T.getData().clear();
            series8T.getData().clear();
            lastSample1Ms = -1L;
            lastSample8Ms = -1L;
            bar1T.renderPlaceholder(1);
            bar8T.renderPlaceholder(8);
            speedupBanner.setText("Benchmark running: measuring 1-Thread baseline first, then 8-Thread parallel...");

            Path tempDir = Paths.get(System.getProperty("java.io.tmpdir"), "mini-idm-bench");
            runner.startBenchmark(url, tempDir);
        });

        cancelBtn.setOnAction(e -> runner.cancelBenchmark());
    }

    private void refreshUi() {
        boolean running = runner.isRunning();
        runBtn.setDisable(running);
        cancelBtn.setDisable(!running);
        statusLabel.setText(runner.getStatusMessage());

        DownloadProgressSnapshot snap1 = runner.getSingleThreadSnapshot();
        DownloadProgressSnapshot snap8 = runner.getMultiThreadSnapshot();

        updateLane(snap1, bar1T, pct1T, time1T, avg1T, peak1T, state1T);
        updateLane(snap8, bar8T, pct8T, time8T, avg8T, peak8T, state8T);

        if (snap1.status() == DownloadStatus.DOWNLOADING && snap1.elapsedMillis() - lastSample1Ms >= 180L) {
            lastSample1Ms = snap1.elapsedMillis();
            series1T.getData().add(new XYChart.Data<>(
                    snap1.elapsedMillis() / 1000.0,
                    snap1.instantSpeedBytesPerSec() / (1024.0 * 1024.0)
            ));
        }

        if (snap8.status() == DownloadStatus.DOWNLOADING && snap8.elapsedMillis() - lastSample8Ms >= 180L) {
            lastSample8Ms = snap8.elapsedMillis();
            series8T.getData().add(new XYChart.Data<>(
                    snap8.elapsedMillis() / 1000.0,
                    snap8.instantSpeedBytesPerSec() / (1024.0 * 1024.0)
            ));
        }

        if (runner.getActivePhase() == 3
                && snap1.status() == DownloadStatus.COMPLETED
                && snap8.status() == DownloadStatus.COMPLETED) {
            double speedup = snap8.elapsedMillis() > 0
                    ? (double) snap1.elapsedMillis() / snap8.elapsedMillis()
                    : 1.0;
            long savedMs = Math.max(0L, snap1.elapsedMillis() - snap8.elapsedMillis());
            speedupBanner.setText(String.format(
                    "Result: 8 Threads = %.2fx Faster  |  1T: %s (%s)  vs  8T: %s (%s)  |  Time Saved: %s",
                    speedup,
                    FormatUtils.formatDuration(snap1.elapsedMillis()),
                    FormatUtils.formatSpeed(snap1.averageSpeedBytesPerSec()),
                    FormatUtils.formatDuration(snap8.elapsedMillis()),
                    FormatUtils.formatSpeed(snap8.averageSpeedBytesPerSec()),
                    FormatUtils.formatDuration(savedMs)
            ));
        }
    }

    private void updateLane(
            DownloadProgressSnapshot snap,
            SegmentedProgressBar bar,
            Label pct,
            Label time,
            Label avg,
            Label peak,
            Label state
    ) {
        if (!snap.segments().isEmpty()) {
            bar.updateSegments(snap.segments());
        }
        pct.setText(String.format("%.1f%%", snap.getOverallProgress() * 100.0));
        time.setText(FormatUtils.formatDuration(snap.elapsedMillis()));
        avg.setText(FormatUtils.formatSpeed(snap.averageSpeedBytesPerSec()));
        peak.setText(FormatUtils.formatSpeed(snap.peakSpeedBytesPerSec()));
        state.setText("• " + snap.status().getLabel());
    }

    public void shutdown() {
        uiPoller.stop();
        runner.cancelBenchmark();
    }
}
