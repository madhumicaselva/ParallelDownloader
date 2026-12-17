package com.miniidm.ui;

import com.miniidm.model.DownloadProgressSnapshot.SegmentSnapshot;
import com.miniidm.util.FormatUtils;
import javafx.geometry.Insets;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.Rectangle;

import java.util.ArrayList;
import java.util.List;

/**
 * Custom multi-segment progress bar that splits into 1–16 color-coded slots filling simultaneously.
 */
public class SegmentedProgressBar extends HBox {

    private final double barHeight;
    private final List<SlotView> slots = new ArrayList<>();
    private int renderedSegmentCount = -1;

    public SegmentedProgressBar(double barHeight) {
        this.barHeight = barHeight;
        setSpacing(3);
        setPadding(new Insets(2));
        setStyle("-fx-background-color: #090E1A; -fx-background-radius: 8; -fx-border-color: #1E293B; -fx-border-radius: 8;");
        setMinHeight(barHeight + 6);
        setPrefHeight(barHeight + 6);
        setMaxWidth(Double.MAX_VALUE);
        renderPlaceholder(8);
    }

    public void renderPlaceholder(int segmentCount) {
        int count = Math.max(1, segmentCount);
        if (count == renderedSegmentCount && !slots.isEmpty()) {
            for (SlotView slot : slots) {
                slot.update(0.0, "#334155", "Idle");
            }
            return;
        }
        rebuildSlots(count);
    }

    public void updateSegments(List<SegmentSnapshot> segments) {
        if (segments == null || segments.isEmpty()) {
            return;
        }
        if (segments.size() != renderedSegmentCount) {
            rebuildSlots(segments.size());
        }
        for (int i = 0; i < segments.size(); i++) {
            SegmentSnapshot seg = segments.get(i);
            String tip = String.format(
                    "Segment #%d (%s)\nRange: %,d - %,d\nProgress: %.1f%% (%s / %s)\nSpeed: %s",
                    seg.index() + 1,
                    seg.state().getLabel(),
                    seg.startByte(),
                    seg.endByte(),
                    seg.progress() * 100.0,
                    FormatUtils.formatBytes(seg.downloadedBytes()),
                    FormatUtils.formatBytes(seg.totalBytes()),
                    FormatUtils.formatSpeed(seg.speedBytesPerSec())
            );
            slots.get(i).update(seg.progress(), seg.colorHex(), tip);
        }
    }

    private void rebuildSlots(int count) {
        getChildren().clear();
        slots.clear();
        renderedSegmentCount = count;
        for (int i = 0; i < count; i++) {
            SlotView slot = new SlotView(barHeight);
            HBox.setHgrow(slot, Priority.ALWAYS);
            slots.add(slot);
            getChildren().add(slot);
        }
    }

    private static final class SlotView extends StackPane {
        private final Rectangle fillRect;
        private final Pane fillContainer;
        private final Tooltip tooltip;
        private double currentProgress = 0.0;

        SlotView(double barHeight) {
            setMinWidth(10);
            setPrefWidth(Region.USE_COMPUTED_SIZE);
            setMaxWidth(Double.MAX_VALUE);
            setMinHeight(barHeight);
            setPrefHeight(barHeight);
            setStyle("-fx-background-color: #1E293B; -fx-background-radius: 4;");

            fillContainer = new Pane();
            fillContainer.setMinHeight(barHeight);
            fillContainer.setPrefHeight(barHeight);
            fillContainer.setMaxWidth(Double.MAX_VALUE);

            Rectangle clip = new Rectangle();
            clip.widthProperty().bind(fillContainer.widthProperty());
            clip.heightProperty().bind(fillContainer.heightProperty());
            clip.setArcWidth(6);
            clip.setArcHeight(6);
            fillContainer.setClip(clip);

            fillRect = new Rectangle(0, barHeight);
            fillRect.heightProperty().bind(fillContainer.heightProperty());
            fillRect.setFill(Color.web("#38BDF8"));
            fillContainer.getChildren().add(fillRect);

            fillContainer.widthProperty().addListener((obs, oldW, newW) ->
                    fillRect.setWidth(Math.max(0, newW.doubleValue() * currentProgress)));

            getChildren().add(fillContainer);

            tooltip = new Tooltip("Segment ready");
            Tooltip.install(this, tooltip);
        }

        void update(double progress, String colorHex, String tooltipText) {
            this.currentProgress = Math.max(0.0, Math.min(1.0, progress));
            fillRect.setFill(Color.web(colorHex));
            fillRect.setWidth(Math.max(0, fillContainer.getWidth() * this.currentProgress));
            tooltip.setText(tooltipText);
        }
    }
}
