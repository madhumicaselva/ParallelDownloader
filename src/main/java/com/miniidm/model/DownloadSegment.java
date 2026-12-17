package com.miniidm.model;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Tracks the byte range, downloaded offset, live throughput, and visual color of a single download segment.
 */
public class DownloadSegment {

    private static final String[] PALETTE = {
        "#38BDF8", "#818CF8", "#A78BFA", "#F472B6",
        "#FB7185", "#FB923C", "#FBBF24", "#34D399",
        "#2DD4BF", "#22D3EE", "#60A5FA", "#C084FC",
        "#E879F9", "#F97316", "#84CC16", "#10B981"
    };

    private final int index;
    private final long startByte;
    private final long endByte;
    private final String colorHex;
    private final AtomicLong downloadedBytes = new AtomicLong(0L);
    private final AtomicLong currentSpeedBytesPerSec = new AtomicLong(0L);
    private volatile SegmentState state = SegmentState.PENDING;

    public DownloadSegment(int index, long startByte, long endByte) {
        this.index = index;
        this.startByte = startByte;
        this.endByte = endByte;
        this.colorHex = PALETTE[index % PALETTE.length];
    }

    public int getIndex() {
        return index;
    }

    public long getStartByte() {
        return startByte;
    }

    public long getEndByte() {
        return endByte;
    }

    public String getColorHex() {
        return colorHex;
    }

    public long getTotalBytes() {
        if (endByte < startByte) {
            return 0L;
        }
        return (endByte - startByte) + 1L;
    }

    public long getDownloadedBytes() {
        return downloadedBytes.get();
    }

    public void addDownloadedBytes(long delta) {
        downloadedBytes.addAndGet(delta);
    }

    public long getCurrentOffset() {
        return startByte + downloadedBytes.get();
    }

    public long getRemainingBytes() {
        return Math.max(0L, getTotalBytes() - downloadedBytes.get());
    }

    public boolean isComplete() {
        return getTotalBytes() > 0 && downloadedBytes.get() >= getTotalBytes();
    }

    public double getProgress() {
        long total = getTotalBytes();
        if (total <= 0) {
            return 0.0;
        }
        return Math.min(1.0, (double) downloadedBytes.get() / total);
    }

    public long getCurrentSpeedBytesPerSec() {
        return currentSpeedBytesPerSec.get();
    }

    public void setCurrentSpeedBytesPerSec(long bytesPerSec) {
        currentSpeedBytesPerSec.set(Math.max(0L, bytesPerSec));
    }

    public SegmentState getState() {
        return state;
    }

    public void setState(SegmentState state) {
        this.state = state;
    }
}
