package com.miniidm.ui;

import com.miniidm.core.DownloadEngine;
import com.miniidm.core.LocalDemoServer;
import com.miniidm.model.DownloadProgressSnapshot;
import com.miniidm.model.DownloadProgressSnapshot.SegmentSnapshot;
import com.miniidm.model.DownloadStatus;
import com.miniidm.util.FormatUtils;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.chart.AreaChart;
import javafx.scene.chart.NumberAxis;
import javafx.scene.chart.XYChart;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Primary downloader workspace featuring 8–16 color-coded parallel segments,
 * Pause/Resume controls, live segment worker cards, and a real-time throughput AreaChart.
 */
public class DownloaderPane extends VBox {

    private static final int MAX_CHART_POINTS = 120;

    private final DownloadEngine engine = new DownloadEngine();
    private final LocalDemoServer demoServer;
    private final Consumer<String> urlSyncCallback;

    private final TextField urlField = new TextField();
    private final TextField outputDirField = new TextField();
    private final Slider threadSlider = new Slider(8, 16, 8);
    private final Label threadCountLabel = new Label("8 Segments");

    private final Button demoUrlBtn = new Button("Use Demo URL (12 MB)");
    private final Button browseDirBtn = new Button("Browse");
    private final Button startBtn = new Button("Download");
    private final Button pauseBtn = new Button("Pause");
    private final Button resumeBtn = new Button("Resume");
    private final Button cancelBtn = new Button("Cancel");

    private final Label statusLabel = new Label("Ready. Paste a file URL or click 'Use Demo URL' to test locally.");
    private final Label progressValueLabel = new Label("0.0%");
    private final Label bytesValueLabel = new Label("0 B / --");
    private final Label speedValueLabel = new Label("0 KB/s");
    private final Label peakValueLabel = new Label("0 KB/s");
    private final Label elapsedValueLabel = new Label("0 ms");
    private final Label threadsValueLabel = new Label("0 / 8");

    private final SegmentedProgressBar segmentedProgressBar = new SegmentedProgressBar(28);
    private final FlowPane segmentCardsPane = new FlowPane(10, 10);
    private final List<SegmentCard> segmentCards = new ArrayList<>();

    private final NumberAxis xAxis = new NumberAxis();
    private final NumberAxis yAxis = new NumberAxis();
    private final AreaChart<Number, Number> speedChart = new AreaChart<>(xAxis, yAxis);
    private final XYChart.Series<Number, Number> speedSeries = new XYChart.Series<>();

    private final Timeline uiPoller;
    private long lastChartSampleMs = -1L;

    public DownloaderPane(LocalDemoServer demoServer, Consumer<String> urlSyncCallback) {
        this.demoServer = demoServer;
        this.urlSyncCallback = urlSyncCallback;

        setSpacing(14);
        setPadding(new Insets(16));

        Path defaultDir = Paths.get(System.getProperty("user.home"), "Downloads", "MiniIDM");
        outputDirField.setText(defaultDir.toString());
        outputDirField.setEditable(false);

        getChildren().addAll(
                buildControlCard(),
                buildTelemetryCard(),
                buildSegmentsCard(),
                buildChartCard()
        );

        wireActions();
        updateButtonStates(DownloadStatus.IDLE);

        uiPoller = new Timeline(new KeyFrame(Duration.millis(120), e -> refreshUi()));
        uiPoller.setCycleCount(Timeline.INDEFINITE);
        uiPoller.play();
    }

    private VBox buildControlCard() {
        VBox card = new VBox(12);
        card.getStyleClass().add("card");

        urlField.setPromptText("Paste HTTP/HTTPS file URL (e.g., https://... or local demo URL)");
        HBox.setHgrow(urlField, Priority.ALWAYS);

        demoUrlBtn.setOnAction(e -> activateDemoUrl());

        HBox urlRow = new HBox(10, urlField, demoUrlBtn);
        urlRow.setAlignment(Pos.CENTER_LEFT);

        threadSlider.setMajorTickUnit(2);
        threadSlider.setMinorTickCount(1);
        threadSlider.setSnapToTicks(true);
        threadSlider.setShowTickMarks(true);
        threadSlider.setPrefWidth(190);
        threadSlider.valueProperty().addListener((obs, oldVal, newVal) -> {
            int count = (int) Math.round(newVal.doubleValue());
            threadCountLabel.setText(count + " Segments");
            if (engine.getStatus() == DownloadStatus.IDLE
                    || engine.getStatus() == DownloadStatus.COMPLETED
                    || engine.getStatus() == DownloadStatus.CANCELLED) {
                segmentedProgressBar.renderPlaceholder(count);
                threadsValueLabel.setText("0 / " + count);
            }
        });
        threadCountLabel.getStyleClass().add("section-title");
        threadCountLabel.setMinWidth(95);

        HBox.setHgrow(outputDirField, Priority.ALWAYS);
        browseDirBtn.setOnAction(e -> chooseOutputDirectory());

        startBtn.getStyleClass().add("btn-primary");
        pauseBtn.getStyleClass().add("btn-warning");
        resumeBtn.getStyleClass().add("btn-success");
        cancelBtn.getStyleClass().add("btn-danger");

        HBox optionsRow = new HBox(
                10,
                new Label("Save to:"),
                outputDirField,
                browseDirBtn,
                new Region() {{ setMinWidth(8); }},
                new Label("Threads:"),
                threadSlider,
                threadCountLabel
        );
        optionsRow.setAlignment(Pos.CENTER_LEFT);

        HBox actionsRow = new HBox(10, startBtn, pauseBtn, resumeBtn, cancelBtn, statusLabel);
        actionsRow.setAlignment(Pos.CENTER_LEFT);
        statusLabel.getStyleClass().add("status-banner");
        HBox.setHgrow(statusLabel, Priority.ALWAYS);

        card.getChildren().addAll(urlRow, optionsRow, actionsRow);
        return card;
    }

    private VBox buildTelemetryCard() {
        VBox card = new VBox(12);
        card.getStyleClass().add("card");

        HBox kpiRow = new HBox(
                12,
                makeKpi("OVERALL PROGRESS", progressValueLabel),
                makeKpi("DOWNLOADED", bytesValueLabel),
                makeKpi("LIVE SPEED", speedValueLabel),
                makeKpi("PEAK SPEED", peakValueLabel),
                makeKpi("ELAPSED TIME", elapsedValueLabel),
                makeKpi("ACTIVE THREADS", threadsValueLabel)
        );

        Label segTitle = new Label("Simultaneous Byte-Range Progress (8–16 Color-Coded Segments)");
        segTitle.getStyleClass().add("section-title");

        card.getChildren().addAll(kpiRow, segTitle, segmentedProgressBar);
        return card;
    }

    private VBox buildSegmentsCard() {
        VBox card = new VBox(10);
        card.getStyleClass().add("card");

        Label title = new Label("Worker Threads & Byte Segments");
        title.getStyleClass().add("section-title");

        segmentCardsPane.setPrefWrapLength(960);

        ScrollPane scroll = new ScrollPane(segmentCardsPane);
        scroll.setFitToWidth(true);
        scroll.setPrefHeight(165);
        scroll.setMinHeight(120);

        card.getChildren().addAll(title, scroll);
        return card;
    }

    private VBox buildChartCard() {
        VBox card = new VBox(8);
        card.getStyleClass().add("card");
        VBox.setVgrow(card, Priority.ALWAYS);

        Label title = new Label("Live Throughput Graph (MB/s)");
        title.getStyleClass().add("section-title");

        xAxis.setLabel("Elapsed Time (s)");
        xAxis.setAutoRanging(true);
        xAxis.setForceZeroInRange(false);

        yAxis.setLabel("Speed (MB/s)");
        yAxis.setAutoRanging(true);
        yAxis.setForceZeroInRange(true);

        speedSeries.setName("Aggregate Speed (MB/s)");
        speedChart.getData().add(speedSeries);
        speedChart.setCreateSymbols(false);
        speedChart.setAnimated(false);
        speedChart.setLegendVisible(false);
        speedChart.setPrefHeight(220);
        VBox.setVgrow(speedChart, Priority.ALWAYS);

        card.getChildren().addAll(title, speedChart);
        return card;
    }

    private VBox makeKpi(String title, Label valueLabel) {
        VBox box = new VBox(4);
        box.getStyleClass().add("kpi-card");
        HBox.setHgrow(box, Priority.ALWAYS);

        Label lbl = new Label(title);
        lbl.getStyleClass().add("kpi-label");
        valueLabel.getStyleClass().add("kpi-value");

        box.getChildren().addAll(lbl, valueLabel);
        return box;
    }

    private void wireActions() {
        startBtn.setOnAction(e -> startDownload());
        pauseBtn.setOnAction(e -> engine.pause());
        resumeBtn.setOnAction(e -> engine.resume());
        cancelBtn.setOnAction(e -> engine.cancel());
    }

    private void activateDemoUrl() {
        try {
            if (!demoServer.isRunning()) {
                demoServer.start();
            }
            String demoUrl = demoServer.getDemoUrl();
            urlField.setText(demoUrl);
            if (urlSyncCallback != null) {
                urlSyncCallback.accept(demoUrl);
            }
            statusLabel.setText("Local Demo Server ready (" + demoUrl + "). Click Download!");
        } catch (IOException ex) {
            statusLabel.setText("Could not start local demo server: " + ex.getMessage());
        }
    }

    private void chooseOutputDirectory() {
        DirectoryChooser chooser = new DirectoryChooser();
        chooser.setTitle("Select Download Folder");
        File current = new File(outputDirField.getText());
        if (current.exists() && current.isDirectory()) {
            chooser.setInitialDirectory(current);
        }
        Window owner = getScene() != null ? getScene().getWindow() : null;
        File chosen = chooser.showDialog(owner);
        if (chosen != null) {
            outputDirField.setText(chosen.getAbsolutePath());
        }
    }

    private void startDownload() {
        String url = urlField.getText() != null ? urlField.getText().trim() : "";
        if (url.isEmpty()) {
            statusLabel.setText("Please paste a valid HTTP/HTTPS URL or click 'Use Demo URL'.");
            return;
        }
        if (urlSyncCallback != null) {
            urlSyncCallback.accept(url);
        }
        int segCount = (int) Math.round(threadSlider.getValue());
        speedSeries.getData().clear();
        lastChartSampleMs = -1L;
        segmentedProgressBar.renderPlaceholder(segCount);

        Path outputDir = Paths.get(outputDirField.getText());
        engine.startDownload(url, outputDir, segCount);
    }

    private void refreshUi() {
        DownloadProgressSnapshot snap = engine.getSnapshot();
        updateButtonStates(snap.status());
        statusLabel.setText(snap.statusMessage());

        progressValueLabel.setText(String.format("%.1f%%", snap.getOverallProgress() * 100.0));
        bytesValueLabel.setText(FormatUtils.formatBytes(snap.downloadedBytes()) + " / " + FormatUtils.formatBytes(snap.totalBytes()));
        speedValueLabel.setText(FormatUtils.formatSpeed(snap.instantSpeedBytesPerSec()));
        peakValueLabel.setText(FormatUtils.formatSpeed(snap.peakSpeedBytesPerSec()));
        elapsedValueLabel.setText(FormatUtils.formatDuration(snap.elapsedMillis()));

        int totalSegs = snap.segments().isEmpty() ? (int) Math.round(threadSlider.getValue()) : snap.segments().size();
        threadsValueLabel.setText(snap.activeThreads() + " / " + totalSegs);

        if (!snap.segments().isEmpty()) {
            segmentedProgressBar.updateSegments(snap.segments());
            updateSegmentCards(snap.segments());
        }

        if (snap.status() == DownloadStatus.DOWNLOADING) {
            long elapsedMs = snap.elapsedMillis();
            if (elapsedMs - lastChartSampleMs >= 200L) {
                lastChartSampleMs = elapsedMs;
                double seconds = elapsedMs / 1000.0;
                double mbps = snap.instantSpeedBytesPerSec() / (1024.0 * 1024.0);
                speedSeries.getData().add(new XYChart.Data<>(seconds, mbps));
                if (speedSeries.getData().size() > MAX_CHART_POINTS) {
                    speedSeries.getData().remove(0);
                }
            }
        }
    }

    private void updateSegmentCards(List<SegmentSnapshot> snapshots) {
        if (segmentCards.size() != snapshots.size()) {
            segmentCards.clear();
            segmentCardsPane.getChildren().clear();
            for (SegmentSnapshot seg : snapshots) {
                SegmentCard card = new SegmentCard(seg.index(), seg.colorHex());
                segmentCards.add(card);
                segmentCardsPane.getChildren().add(card);
            }
        }
        for (int i = 0; i < snapshots.size(); i++) {
            segmentCards.get(i).update(snapshots.get(i));
        }
    }

    private void updateButtonStates(DownloadStatus status) {
        boolean idleOrDone = status == DownloadStatus.IDLE
                || status == DownloadStatus.COMPLETED
                || status == DownloadStatus.CANCELLED
                || status == DownloadStatus.ERROR;

        startBtn.setDisable(!idleOrDone);
        threadSlider.setDisable(!idleOrDone);
        pauseBtn.setDisable(status != DownloadStatus.DOWNLOADING);
        resumeBtn.setDisable(status != DownloadStatus.PAUSED);
        cancelBtn.setDisable(idleOrDone);
    }

    public void shutdown() {
        uiPoller.stop();
        engine.cancel();
    }

    private static final class SegmentCard extends VBox {
        private final Label titleLabel = new Label();
        private final Label pctLabel = new Label();
        private final Label detailLabel = new Label();
        private final ProgressBar miniBar = new ProgressBar(0);

        SegmentCard(int index, String colorHex) {
            getStyleClass().add("sub-card");
            setPrefWidth(195);
            setSpacing(5);

            Circle dot = new Circle(5, Color.web(colorHex));
            titleLabel.setText("Thread #" + (index + 1));
            titleLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 12px; -fx-text-fill: #F1F5F9;");

            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);

            pctLabel.setText("0%");
            pctLabel.setStyle("-fx-font-weight: bold; -fx-font-size: 11px; -fx-text-fill: " + colorHex + ";");

            HBox header = new HBox(6, dot, titleLabel, spacer, pctLabel);
            header.setAlignment(Pos.CENTER_LEFT);

            miniBar.setMaxWidth(Double.MAX_VALUE);
            miniBar.setPrefHeight(7);
            miniBar.setStyle("-fx-accent: " + colorHex + ";");

            detailLabel.setText("Pending");
            detailLabel.setStyle("-fx-font-size: 11px; -fx-text-fill: #94A3B8;");

            getChildren().addAll(header, miniBar, detailLabel);
        }

        void update(SegmentSnapshot snap) {
            miniBar.setProgress(snap.progress());
            pctLabel.setText(String.format("%.0f%%", snap.progress() * 100.0));
            detailLabel.setText(snap.state().getLabel() + " • " + FormatUtils.formatSpeed(snap.speedBytesPerSec()));
        }
    }
}
