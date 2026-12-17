package com.miniidm.model;

/**
 * Remote file metadata discovered before splitting the download into byte-range segments.
 */
public record DownloadMetadata(
        String url,
        String fileName,
        long contentLength,
        boolean rangeSupported
) {
    public boolean canSegment() {
        return rangeSupported && contentLength > 0;
    }
}
