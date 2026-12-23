package local.scribe.livetranscript;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

final class GeminiTranscriber {
    private static final String HOST = "generativelanguage.googleapis.com";
    private static final String BASE = "https://" + HOST;
    private static final String MODEL = "gemini-transcribe-1";
    private static final long MAX_RESPONSE_BYTES = 100_000_000L;
    private static final long MAX_WAIT_NANOS = TimeUnit.MINUTES.toNanos(30);
    private static final int CONNECT_TIMEOUT_MS = 20_000;
    private static final int READ_TIMEOUT_MS = 90_000;
    private static final int POLL_INTERVAL_MS = 2_500;

    static final class Failure extends IOException {
        final boolean rejectedKey;

        Failure(String message) {
            this(message, false);
        }

        Failure(String message, boolean rejectedKey) {
            super(message);
            this.rejectedKey = rejectedKey;
        }
    }

    static final class Result {
        final List<EpisodeTranscript.Word> words;
        final long firstMs;
        final long endMs;

        Result(List<EpisodeTranscript.Word> words, long firstMs, long endMs) {
            this.words = List.copyOf(words);
            this.firstMs = firstMs;
            this.endMs = endMs;
        }
    }

    private final String key;
    private final Consumer<String> progress;

    private final IntConsumer percentage;

    GeminiTranscriber(String key, Consumer<String> progress, IntConsumer percentage) {
        this.percentage = percentage;
        this.key = key;
        this.progress = progress;
    }

    Result transcribe(File cache, String mediaUrl, SpeechLanguage language) throws IOException, JSONException, InterruptedException {
        File audio = File.createTempFile("gemini-episode-", ".audio", cache);
        String remoteFile = null;
        String interactionPath = null;
        try {
            String mimeType = download(mediaUrl, audio);
            if (Thread.interrupted()) throw new InterruptedException();
            progress.accept("Uploading audio to Gemini…");
            JSONObject file = upload(audio, mimeType);
            remoteFile = pathFor("files", file.getString("name"));
            String audioUri = awaitFile(file, remoteFile);

            if (Thread.interrupted()) throw new InterruptedException();
            progress.accept("Transcribing with Gemini…");
            JSONObject response = googleRequest("POST", "/v1beta/interactions", transcriptionRequest(audioUri, mimeType, language));
            if (response.has("id")) interactionPath = pathFor("interactions", response.getString("id"));
            long deadline = System.nanoTime() + MAX_WAIT_NANOS;
            while ("in_progress".equals(response.optString("status"))
                    || "queued".equals(response.optString("status"))) {
                if (interactionPath == null || System.nanoTime() >= deadline) {
                    throw new Failure("Gemini timed out.");
                }
                Thread.sleep(POLL_INTERVAL_MS);
                response = googleRequest("GET", interactionPath, null);
            }
            if (!"completed".equals(response.optString("status"))) {
                throw new Failure("Gemini transcription incomplete.");
            }
            return parseResult(response);
        } finally {
            audio.delete();
            deleteRemote(interactionPath);
            deleteRemote(remoteFile);
        }
    }

    private String download(String mediaUrl, File file) throws IOException {
        try {
            EpisodeAudio.Download audio = EpisodeAudio.download(mediaUrl, file, percentage);
            return audioMimeType(audio.contentType, audio.redirectedPath, audio.path);
        } catch (EpisodeAudio.Failure failure) {
            throw new Failure(failure.getMessage());
        }
    }

    private JSONObject upload(File audio, String mimeType) throws IOException, JSONException {
        HttpURLConnection start = open(new URL(BASE + "/upload/v1beta/files"));
        String uploadUrl;
        try {
            prepareGoogle(start, "POST");
            start.setRequestProperty("X-Goog-Upload-Protocol", "resumable");
            start.setRequestProperty("X-Goog-Upload-Command", "start");
            start.setRequestProperty("X-Goog-Upload-Header-Content-Length", Long.toString(audio.length()));
            start.setRequestProperty("X-Goog-Upload-Header-Content-Type", mimeType);
            writeJson(start, new JSONObject().put("file", new JSONObject().put("display_name", "Podcast audio")));
            requireSuccess(start);
            uploadUrl = start.getHeaderField("X-Goog-Upload-URL");
        } finally {
            start.disconnect();
        }
        if (uploadUrl == null) throw new Failure("Missing Gemini upload URL.");
        URL url = new URL(uploadUrl);
        if (!"https".equals(url.getProtocol()) || !HOST.equalsIgnoreCase(url.getHost())) {
            throw new Failure("Invalid Gemini upload URL.");
        }
        HttpURLConnection upload = open(url);
        try {
            upload.setInstanceFollowRedirects(false);
            upload.setRequestMethod("POST");
            upload.setRequestProperty("Content-Type", mimeType);
            upload.setRequestProperty("X-Goog-Upload-Offset", "0");
            upload.setRequestProperty("X-Goog-Upload-Command", "upload, finalize");
            upload.setDoOutput(true);
            upload.setFixedLengthStreamingMode(audio.length());
            try (InputStream input = new FileInputStream(audio); OutputStream output = upload.getOutputStream()) {
                copy(input, output, EpisodeAudio.MAX_BYTES);
            }
            requireSuccess(upload);
            return readJson(upload).getJSONObject("file");
        } finally {
            upload.disconnect();
        }
    }

    private String awaitFile(JSONObject file, String path) throws IOException, JSONException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(5);
        while ("PROCESSING".equals(file.optString("state"))) {
            if (System.nanoTime() >= deadline) throw new Failure("Gemini is preparing audio.");
            Thread.sleep(POLL_INTERVAL_MS);
            file = googleRequest("GET", path, null);
        }
        if ("FAILED".equals(file.optString("state"))) throw new Failure("Gemini can’t read this audio.");
        return file.getString("uri");
    }

    private JSONObject googleRequest(String method, String path, JSONObject payload) throws IOException, JSONException {
        HttpURLConnection connection = open(new URL(BASE + path));
        try {
            prepareGoogle(connection, method);
            if (payload != null) writeJson(connection, payload);
            requireSuccess(connection);
            return "DELETE".equals(method) ? new JSONObject() : readJson(connection);
        } finally {
            connection.disconnect();
        }
    }

    private void deleteRemote(String path) {
        if (path == null) return;
        try {
            googleRequest("DELETE", path, null);
        } catch (IOException | JSONException ignored) {
            // Google expires uploaded files even if cleanup cannot reach the server.
        }
    }

    private void prepareGoogle(HttpURLConnection connection, String method) throws IOException {
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod(method);
        connection.setRequestProperty("x-goog-api-key", key);
    }

    private static JSONObject transcriptionRequest(String uri, String mimeType, SpeechLanguage language) throws JSONException {
        JSONObject input = new JSONObject().put("type", "audio").put("uri", uri).put("mime_type", mimeType);
        JSONObject mode = new JSONObject().put("type", "verbatim")
                .put("timestamp_granularities", new JSONArray().put("word"));
        JSONObject config = new JSONObject().put("mode", mode);
        if (language != null) config.put("language_codes", new JSONArray().put(language.tag));
        return new JSONObject().put("model", MODEL).put("background", true)
                .put("input", new JSONArray().put(input))
                .put("generation_config", new JSONObject().put("transcription_config", config));
    }

    static Result parseResult(JSONObject response) throws JSONException, Failure {
        List<EpisodeTranscript.Word> words = new ArrayList<>();
        long firstMs = -1;
        long previousStartMs = -1;
        long endMs = 0;
        JSONArray steps = response.optJSONArray("steps");
        for (int i = 0; steps != null && i < steps.length(); i++) {
            JSONObject step = steps.getJSONObject(i);
            if (!"model_output".equals(step.optString("type"))) continue;
            JSONArray parts = step.optJSONArray("content");
            for (int j = 0; parts != null && j < parts.length(); j++) {
                JSONArray annotations = parts.getJSONObject(j).optJSONArray("annotations");
                for (int k = 0; annotations != null && k < annotations.length(); k++) {
                    JSONObject annotation = annotations.getJSONObject(k);
                    if (!"word_info".equals(annotation.optString("type"))) continue;
                    String word = annotation.optString("text").strip();
                    if (word.isEmpty()) continue;
                    long start = offsetMs(annotation.optString("start_offset"));
                    long end = offsetMs(annotation.optString("end_offset"));
                    if (start < 0 || end < start || start < previousStartMs) {
                        throw new Failure("Inconsistent Gemini timestamps.");
                    }
                    if (firstMs < 0) firstMs = start;
                    words.add(new EpisodeTranscript.Word(start, end, word, 0, TranscriptEngine.REMOTE));
                    previousStartMs = start;
                    endMs = Math.max(endMs, Math.max(end, start + 1));
                }
            }
        }
        if (words.isEmpty()) throw new Failure("Gemini found no timestamped speech.");
        return new Result(words, firstMs, endMs);
    }

    private static long offsetMs(String value) {
        if (!value.endsWith("s")) return -1;
        try {
            return new BigDecimal(value.substring(0, value.length() - 1)).movePointRight(3)
                    .setScale(0, RoundingMode.HALF_UP).longValueExact();
        } catch (NumberFormatException | ArithmeticException invalid) {
            return -1;
        }
    }

    private static String audioMimeType(String header, String... paths) throws Failure {
        if (header != null) {
            String mime = header.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
            if (mime.equals("audio/x-m4a")) return "audio/mp4";
            if (mime.equals("audio/x-wav") || mime.equals("audio/wave")) return "audio/wav";
            if (mime.startsWith("audio/")) return mime;
            if (mime.equals("video/mp4")) return "audio/mp4";
            if (mime.equals("application/ogg")) return "audio/ogg";
        }
        for (String value : paths) {
            String path = value.toLowerCase(Locale.ROOT);
            if (path.endsWith(".mp3")) return "audio/mpeg";
            if (path.endsWith(".m4a") || path.endsWith(".mp4")) return "audio/mp4";
            if (path.endsWith(".wav")) return "audio/wav";
            if (path.endsWith(".ogg") || path.endsWith(".opus")) return "audio/ogg";
            if (path.endsWith(".flac")) return "audio/flac";
            if (path.endsWith(".aac")) return "audio/aac";
            if (path.endsWith(".webm")) return "audio/webm";
        }
        throw new Failure("Unsupported episode audio format.");
    }

    private static String pathFor(String resource, String name) throws Failure {
        String prefix = resource + "/";
        String id = name.startsWith(prefix) ? name.substring(prefix.length()) : name;
        if (!id.matches("[A-Za-z0-9_-]+")) throw new Failure("Invalid Gemini resource ID.");
        return "/v1beta/" + prefix + id;
    }

    private static HttpURLConnection open(URL url) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setConnectTimeout(CONNECT_TIMEOUT_MS);
        connection.setReadTimeout(READ_TIMEOUT_MS);
        return connection;
    }

    private static void writeJson(HttpURLConnection connection, JSONObject payload) throws IOException {
        byte[] bytes = payload.toString().getBytes(StandardCharsets.UTF_8);
        connection.setRequestProperty("Content-Type", "application/json");
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream output = connection.getOutputStream()) {
            output.write(bytes);
        }
    }

    private static JSONObject readJson(HttpURLConnection connection) throws IOException, JSONException {
        try (InputStream input = connection.getInputStream(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            copy(input, bytes, MAX_RESPONSE_BYTES);
            return new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
        }
    }

    private static long copy(InputStream input, OutputStream output, long limit) throws IOException {
        long total = 0;
        byte[] buffer = new byte[64 * 1024];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
            total += count;
            if (total > limit) throw new Failure("Audio or transcript too large.");
            output.write(buffer, 0, count);
        }
        return total;
    }

    private static void requireSuccess(HttpURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status >= 200 && status < 300) return;
        if (status == 401 || status == 403) throw new Failure("Check your Gemini key and project access.", true);
        if (status == 429) throw new Failure("Gemini limit reached. Try later.");
        throw new Failure("Gemini request failed (HTTP " + status + ").");
    }
}
