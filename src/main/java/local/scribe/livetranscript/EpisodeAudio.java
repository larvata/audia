package local.scribe.livetranscript;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.function.IntConsumer;

final class EpisodeAudio {
    static final long MAX_BYTES = 2_000_000_000L;

    static class Failure extends IOException {
        Failure(String message) {
            super(message);
        }
    }

    static final class Download {
        final String contentType;
        final String path;
        final String redirectedPath;

        Download(String contentType, String path, String redirectedPath) {
            this.contentType = contentType;
            this.path = path;
            this.redirectedPath = redirectedPath;
        }
    }

    static URL secureUrl(URL url) throws IOException {
        if (url.getHost().isEmpty() || url.getUserInfo() != null) {
            throw new Failure("Invalid episode audio address.");
        }
        if ("https".equalsIgnoreCase(url.getProtocol())) return url;
        if (!"http".equalsIgnoreCase(url.getProtocol())) {
            throw new Failure("Use an HTTP or HTTPS audio URL.");
        }
        // Keep the encoded path and signed query intact. Never try cleartext.
        int port = url.getPort() == 80 ? -1 : url.getPort();
        return new URL("https", url.getHost(), port, url.getFile());
    }

    static URL redirect(URL current, String location, int redirects) throws IOException {
        if (redirects >= 10) throw new Failure("Too many audio redirects.");
        if (location == null || location.isBlank()) throw new Failure("Missing episode audio redirect.");
        return secureUrl(new URL(current, location));
    }

    static Download download(String mediaUrl, File file, IntConsumer percentage) throws IOException {
        URL url = secureUrl(new URL(mediaUrl));
        String originalPath = url.getPath();
        for (int redirects = 0; ; redirects++) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(20_000);
            connection.setReadTimeout(90_000);
            try {
                int code = connection.getResponseCode();
                if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                    url = redirect(url, connection.getHeaderField("Location"), redirects);
                    continue;
                }
                return save(connection, code, originalPath, file, percentage);
            } finally {
                connection.disconnect();
            }
        }
    }

    private static Download save(HttpURLConnection connection, int code, String originalPath,
            File file, IntConsumer percentage) throws IOException {
        if (code < 200 || code >= 300) {
            throw new Failure("Download failed (HTTP " + code + ").");
        }
        long length = connection.getContentLengthLong();
        if (length > MAX_BYTES) throw new Failure("Audio exceeds 2 GB.");
        copy(connection.getInputStream(), length, file, percentage);
        return new Download(connection.getContentType(), originalPath, connection.getURL().getPath());
    }

    static void copy(InputStream source, long length, File file, IntConsumer percentage) throws IOException {
        int lastPercent = -1;
        if (source == null) throw new Failure("Can’t open shared audio.");
        long bytes = 0;
        try (InputStream input = source; OutputStream output = new FileOutputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
                bytes += count;
                if (bytes > MAX_BYTES) throw new Failure("Audio exceeds 2 GB.");
                output.write(buffer, 0, count);
                if (length > 0) {
                    int percent = (int) Math.min(100, bytes * 100 / length);
                    if (percent != lastPercent) {
                        percentage.accept(percent);
                        lastPercent = percent;
                    }
                }
            }
        }
        if (bytes == 0) throw new Failure("Empty audio file.");
    }
}
