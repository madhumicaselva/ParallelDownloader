package com.miniidm.model;

import java.util.List;

/**
 * Immutable telemetry snapshot published to the JavaFX UI layer.
 */
public record DownloadProgressSnapshot(
        DownloadStatus status,
        String fileName,
        long totalBytes,
        long downloadedBytes,
        double instantSpeedBytesPerSec,
        double averageSpeedBytesPerSec,
        double peakSpeedBytesPerSec,
        long elapsedMillis,
        int activeThreads,
        boolean rangeSupported,
        String statusMessage,
        List<SegmentSnapshot> segments
) {
    public double getOverallProgress() {
        if (totalBytes <= 0) {
            return 0.0;
        }
        return Math.min(1.0, (double) downloadedBytes / totalBytes);
    }

    public record SegmentSnapshot(
            int index,
            long startByte,
            long endByte,
            long downloadedBytes,
            long totalBytes,
            double progress,
            long speedBytesPerSec,
            SegmentState state,
            String colorHex
    ) {
    }
}
