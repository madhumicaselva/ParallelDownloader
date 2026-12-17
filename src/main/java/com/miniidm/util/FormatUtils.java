package com.miniidm.util;

/**
 * Formatting helpers for byte sizes, transfer speeds, and durations.
 */
public final class FormatUtils {

    private FormatUtils() {
    }

    public static String formatBytes(long bytes) {
        if (bytes < 0) {
            return "Unknown";
        }
        if (bytes < 1024) {
            return bytes + " B";
        }
        double kb = bytes / 1024.0;
        if (kb < 1024) {
            return String.format("%.1f KB", kb);
        }
        double mb = kb / 1024.0;
        if (mb < 1024) {
            return String.format("%.2f MB", mb);
        }
        double gb = mb / 1024.0;
        return String.format("%.2f GB", gb);
    }

    public static String formatSpeed(double bytesPerSec) {
        if (bytesPerSec <= 0) {
            return "0 KB/s";
        }
        double kbPerSec = bytesPerSec / 1024.0;
        if (kbPerSec < 1024) {
            return String.format("%.1f KB/s", kbPerSec);
        }
        double mbPerSec = kbPerSec / 1024.0;
        return String.format("%.2f MB/s", mbPerSec);
    }

    public static String formatDuration(long millis) {
        if (millis < 0) {
            millis = 0;
        }
        if (millis < 1000) {
            return millis + " ms";
        }
        double seconds = millis / 1000.0;
        if (seconds < 60) {
            return String.format("%.2f s", seconds);
        }
        long totalSec = millis / 1000;
        long mins = totalSec / 60;
        long remSec = totalSec % 60;
        return String.format("%d:%02d", mins, remSec);
    }
}
