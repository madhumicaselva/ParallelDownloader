package com.miniidm.core;

import com.miniidm.model.DownloadMetadata;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Probes a remote HTTP/HTTPS URL to determine final redirect target, file name, size, and byte-range support.
 */
public class HttpMetadataResolver {

    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final int MAX_REDIRECTS = 5;
    private static final String USER_AGENT = "MiniIDM/1.0 (JavaFX Multi-Threaded Downloader)";

    private static final Pattern CONTENT_RANGE_TOTAL = Pattern.compile("bytes\\s+\\d+-\\d+/(\\d+|\\*)");
    private static final Pattern FILENAME_PATTERN = Pattern.compile("filename\\s*=\\s*\"?([^\";]+)\"?", Pattern.CASE_INSENSITIVE);
    private static final Pattern FILENAME_STAR_PATTERN = Pattern.compile("filename\\*\\s*=\\s*(?:UTF-8''|utf-8'')([^;]+)");

    public DownloadMetadata resolve(String rawUrl) throws IOException {
        String currentUrl = rawUrl.trim();
        if (!currentUrl.startsWith("http://") && !currentUrl.startsWith("https://")) {
            throw new IOException("URL must start with http:// or https://");
        }

        HttpURLConnection headConn = openFollowingRedirects(currentUrl, "HEAD", null);
        try {
            int code = headConn.getResponseCode();
            String finalUrl = headConn.getURL().toString();
            String disposition = headConn.getHeaderField("Content-Disposition");

            if (code >= 200 && code < 300) {
                long length = headConn.getContentLengthLong();
                String acceptRanges = headConn.getHeaderField("Accept-Ranges");
                boolean rangeSupported = acceptRanges != null && acceptRanges.toLowerCase(Locale.ROOT).contains("bytes");

                if (!rangeSupported || length <= 0) {
                    DownloadMetadata probed = probeWithRangeGet(finalUrl, disposition);
                    if (probed != null) {
                        return probed;
                    }
                }
                return new DownloadMetadata(
                        finalUrl,
                        extractFileName(finalUrl, disposition),
                        length,
                        rangeSupported && length > 0
                );
            }
        } finally {
            headConn.disconnect();
        }

        // Fallback for servers that reject HEAD (405 Method Not Allowed, etc.)
        DownloadMetadata probed = probeWithRangeGet(currentUrl, null);
        if (probed != null) {
            return probed;
        }
        throw new IOException("Unable to inspect remote file metadata for URL: " + rawUrl);
    }

    private DownloadMetadata probeWithRangeGet(String url, String fallbackDisposition) throws IOException {
        HttpURLConnection conn = openFollowingRedirects(url, "GET", "bytes=0-0");
        try {
            int code = conn.getResponseCode();
            String finalUrl = conn.getURL().toString();
            String disposition = conn.getHeaderField("Content-Disposition");
            if (disposition == null) {
                disposition = fallbackDisposition;
            }
            String fileName = extractFileName(finalUrl, disposition);

            if (code == HttpURLConnection.HTTP_PARTIAL) {
                long totalLength = parseTotalFromContentRange(conn.getHeaderField("Content-Range"));
                if (totalLength <= 0) {
                    totalLength = conn.getContentLengthLong();
                }
                return new DownloadMetadata(finalUrl, fileName, totalLength, totalLength > 0);
            }
            if (code >= 200 && code < 300) {
                long length = conn.getContentLengthLong();
                return new DownloadMetadata(finalUrl, fileName, length, false);
            }
            return null;
        } finally {
            conn.disconnect();
        }
    }

    private HttpURLConnection openFollowingRedirects(String initialUrl, String method, String rangeHeader) throws IOException {
        String current = initialUrl;
        for (int hop = 0; hop <= MAX_REDIRECTS; hop++) {
            URL url = URI.create(current).toURL();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Accept-Encoding", "identity");
            if (rangeHeader != null) {
                conn.setRequestProperty("Range", rangeHeader);
            }

            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_MOVED_PERM
                    || status == HttpURLConnection.HTTP_MOVED_TEMP
                    || status == HttpURLConnection.HTTP_SEE_OTHER
                    || status == 307
                    || status == 308) {
                String location = conn.getHeaderField("Location");
                conn.disconnect();
                if (location == null || location.isBlank()) {
                    throw new IOException("Redirect response missing Location header");
                }
                current = URI.create(current).resolve(location).toString();
                continue;
            }
            return conn;
        }
        throw new IOException("Too many redirects (> " + MAX_REDIRECTS + ")");
    }

    private long parseTotalFromContentRange(String contentRange) {
        if (contentRange == null) {
            return -1L;
        }
        Matcher matcher = CONTENT_RANGE_TOTAL.matcher(contentRange.trim());
        if (matcher.find()) {
            String total = matcher.group(1);
            if (!"*".equals(total)) {
                try {
                    return Long.parseLong(total);
                } catch (NumberFormatException ignored) {
                    return -1L;
                }
            }
        }
        return -1L;
    }

    public static String extractFileName(String urlString, String contentDisposition) {
        if (contentDisposition != null && !contentDisposition.isBlank()) {
            Matcher starMatcher = FILENAME_STAR_PATTERN.matcher(contentDisposition);
            if (starMatcher.find()) {
                return sanitizeFileName(URLDecoder.decode(starMatcher.group(1).trim(), StandardCharsets.UTF_8));
            }
            Matcher matcher = FILENAME_PATTERN.matcher(contentDisposition);
            if (matcher.find()) {
                return sanitizeFileName(matcher.group(1).trim());
            }
        }

        try {
            String path = URI.create(urlString).getPath();
            if (path != null && !path.isBlank()) {
                int lastSlash = path.lastIndexOf('/');
                String candidate = lastSlash >= 0 ? path.substring(lastSlash + 1) : path;
                if (!candidate.isBlank()) {
                    return sanitizeFileName(URLDecoder.decode(candidate, StandardCharsets.UTF_8));
                }
            }
        } catch (IllegalArgumentException ignored) {
            // Fall through to default name
        }
        return "downloaded-file.bin";
    }

    private static String sanitizeFileName(String name) {
        String cleaned = name.replaceAll("[\\\\/:*?\"<>|]", "_").trim();
        return cleaned.isEmpty() ? "downloaded-file.bin" : cleaned;
    }
}
