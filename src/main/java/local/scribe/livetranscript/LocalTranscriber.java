package local.scribe.livetranscript;

import android.content.Context;
import android.content.Intent;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.speech.ModelDownloadListener;
import android.speech.RecognitionListener;
import android.speech.RecognitionPart;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import androidx.media3.common.audio.AudioProcessor;
import androidx.media3.common.audio.ChannelMixingAudioProcessor;
import androidx.media3.common.audio.ChannelMixingMatrix;
import androidx.media3.common.audio.SonicAudioProcessor;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

final class LocalTranscriber {
    private static final int SAMPLE_RATE = AudioAlignment.SAMPLE_RATE;
    private static final int BYTES_PER_SECOND = SAMPLE_RATE * Short.BYTES;
    private static final int CHUNK_BYTES = 24 * BYTES_PER_SECOND;
    private static final int OVERLAP_BYTES = 4 * BYTES_PER_SECOND;
    private static final int ACTIVITY_FRAME_BYTES = BYTES_PER_SECOND / 50;
    private static final int ACTIVITY_RMS = 180;
    private static final int MIN_ACTIVE_FRAMES = 8;
    private static final long MIN_MISSING_PASSAGE_MS = 2_500;
    private static final long MIN_EDGE_GAP_MS = 1_500;
    private static final long ESTIMATED_WORD_TAIL_MS = 700;
    private static final long RETRY_CONTEXT_MS = 2_000;
    private static final long MAX_RETRY_WINDOW_MS = 8_000;
    private static final long FOCUSED_WINDOW_MS = 4_500;
    static final long DURATION_TOLERANCE_MS = 2_000;
    private static final long DECODER_TIMEOUT_MS = 15_000;
    private static final long RECOGNITION_TIMEOUT_MS = 65_000;
    private static final int RECOGNITION_ATTEMPTS = 3;
    private static final long RECOGNITION_RETRY_MS = 500;

    private static final class RecognizerUnavailable extends IOException {}

    interface Segments {
        void languageSelected(SpeechLanguage language);
        SavedSegment load(long startMs, long endMs) throws ExecutionException, InterruptedException;
        void save(long startMs, long endMs, List<EpisodeTranscript.Range> gaps, List<EpisodeTranscript.Word> words)
                throws ExecutionException, InterruptedException;
    }

    static final class SavedSegment {
        final boolean covered;
        final List<EpisodeTranscript.Word> words;

        SavedSegment(boolean covered, List<EpisodeTranscript.Word> words) {
            this.covered = covered;
            this.words = words;
        }
    }

    private final Context context;
    private final Consumer<String> progress;
    private final IntConsumer percentage;
    private final Handler main = new Handler(Looper.getMainLooper());

    interface LanguagePicker {
        SpeechLanguage choose() throws IOException, InterruptedException, ExecutionException;
    }

    private final LanguagePicker picker;
    private final ArrayList<String> hints;
    private SpeechLanguage language;
    private boolean modelRequested;
    private static final class MissingModel extends IOException {}

    LocalTranscriber(Context context, Consumer<String> progress, IntConsumer percentage, LanguagePicker picker, ArrayList<String> hints) {
        this.hints = hints;
        this.picker = picker;
        this.context = context;
        this.progress = progress;
        this.percentage = percentage;
    }

    static File cachedEpisode(Context context, String episodeId) {
        var id = java.util.UUID.nameUUIDFromBytes(episodeId.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return new File(context.getCacheDir(), "resume-" + id + ".audio");
    }

    // On success the caller owns the file until the sound scan finishes.
    File transcribe(String episodeId, String url, android.net.Uri shared, long playbackDurationMs, EpisodeTranscript.Range target,
            long resumeMs, SpeechLanguage selected, Segments segments)
            throws IOException, InterruptedException, ExecutionException,
            AudioProcessor.UnhandledAudioFormatException {
        language = selected;
        File audio = cachedEpisode(context, episodeId);
        boolean reuse = shared == null && resumeMs > 0 && audio.length() > 0;
        if (!reuse) {
            File download = File.createTempFile("local-episode-", ".audio", context.getCacheDir());
            try {
                if (shared == null) {
                    EpisodeAudio.download(url, download, percentage);
                } else {
                    progress.accept("Reading shared audio…");
                    EpisodeAudio.copy(context.getContentResolver().openInputStream(shared), -1, download, percentage);
                    MediaExtractor probe = new MediaExtractor();
                    try {
                        probe.setDataSource(download.getAbsolutePath());
                        long duration = selectAudioTrack(probe).getLong(MediaFormat.KEY_DURATION, 0) / 1000;
                        verifySharedDuration(playbackDurationMs, duration);
                    } finally {
                        probe.release();
                    }
                }
                if (target == null) {
                    java.nio.file.Files.move(download.toPath(), audio.toPath(),
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } else {
                    audio = download;
                }
            } finally {
                if (audio != download) download.delete();
            }
        }
        boolean handedOff = false;
        try {
            progress.accept(language == null ? "Detecting language…" : "Transcribing in " + language.label + "…");
            transcribeFile(audio, playbackDurationMs, target, resumeMs, segments);
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            handedOff = true;
            return audio;
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw stopped;
        } finally {
            if (!handedOff && (target != null || !Thread.currentThread().isInterrupted())) audio.delete();
        }
    }

    private void transcribeFile(File audio, long playbackDurationMs, EpisodeTranscript.Range target,
            long resumeMs, Segments segments) throws IOException, InterruptedException, ExecutionException,
            AudioProcessor.UnhandledAudioFormatException {
        File pcm = File.createTempFile("local-speech-", ".pcm", context.getCacheDir());
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(audio.getAbsolutePath());
            MediaFormat format = selectAudioTrack(extractor);
            long audioDurationMs = format.getLong(MediaFormat.KEY_DURATION, 0) / 1000;
            verifyDuration(playbackDurationMs, audioDurationMs);
            MediaCodec decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            try {
                decoder.configure(format, null, null, 0);
                decoder.start();
                long durationMs = audioDurationMs > 0 ? audioDurationMs : playbackDurationMs;
                Chunks chunks = new Chunks(pcm, target, durationMs, resumeMs, segments);
                if (resumeMs > 0) {
                    // Decode a short lead-in for recognition, but never commit it over saved speech.
                    extractor.seekTo(Math.max(0, resumeMs - RETRY_CONTEXT_MS) * 1000,
                            MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    if (extractor.getSampleTime() < 0 || extractor.getSampleTime() > resumeMs * 1000) {
                        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                    }
                    chunks.reportProgress(resumeMs);
                }

                decode(extractor, decoder, chunks);
                if (!chunks.foundSpeech && resumeMs == 0) {
                    throw new EpisodeAudio.Failure(target == null ? "No timestamped speech found."
                            : "No timed speech in this gap.");
                }
                percentage.accept(100);
            } finally {
                decoder.release();
            }
        } finally {
            extractor.release();
            pcm.delete();
        }
    }

    static final class DurationMismatch extends EpisodeAudio.Failure {
        DurationMismatch(String message) { super(message); }
    }

    static void verifySharedDuration(long player, long file) throws EpisodeAudio.Failure {
        if (player <= 0 || file <= 0) throw new EpisodeAudio.Failure("Can’t verify audio length.");
        if (Math.abs(player - file) > DURATION_TOLERANCE_MS) {
            throw new EpisodeAudio.Failure("File " + elapsed(file) + " · AntennaPod "
                    + elapsed(player) + ". Share the current episode’s file.");
        }
    }

    static void verifyDuration(long playbackDurationMs, long downloadDurationMs) throws EpisodeAudio.Failure {
        if (playbackDurationMs > 0 && downloadDurationMs > 0
                && Math.abs(playbackDurationMs - downloadDurationMs) > DURATION_TOLERANCE_MS) {
            throw new DurationMismatch("Download " + elapsed(downloadDurationMs)
                    + " · AntennaPod " + elapsed(playbackDurationMs)
                    + "\n\nIn AntennaPod, choose Share → Media file → Audia.");
        }
    }

    static int progressPercent(long startMs, long endMs, long processedMs) {
        if (endMs <= startMs) return -1;
        return (int) Math.max(0, Math.min(99, (processedMs - startMs) * 100.0 / (endMs - startMs)));
    }

    private static MediaFormat selectAudioTrack(MediaExtractor extractor) throws IOException {
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            MediaFormat format = extractor.getTrackFormat(i);
            String mime = format.getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                extractor.selectTrack(i);
                return format;
            }
        }
        throw new EpisodeAudio.Failure("No supported audio track.");
    }

    private abstract static class PcmSink {
        boolean done;
        long originMs = -1;
        void setOrigin(long presentationUs) {
            if (originMs < 0) originMs = Math.max(0, presentationUs / 1000);
        }
        abstract void write(ByteBuffer data) throws IOException, InterruptedException, ExecutionException;
        abstract void flush(boolean last) throws IOException, InterruptedException, ExecutionException;
    }

    // A separate decoder pass starts only after recognition has released its decoder.
    static java.util.TreeMap<Long, SoundKind> labelCached(Context context, File file, long duration, long start, long until,
            IntConsumer progress)
            throws IOException, InterruptedException, ExecutionException, AudioProcessor.UnhandledAudioFormatException {
        var labels = new java.util.TreeMap<Long, SoundKind>();
        MediaExtractor extractor = new MediaExtractor();
        try {
            extractor.setDataSource(file.getAbsolutePath());
            var format = selectAudioTrack(extractor);
            long actual = format.getLong(MediaFormat.KEY_DURATION, 0) / 1000;
            verifyDuration(duration, actual);
            if (actual <= 0 || duration <= 0) throw new EpisodeAudio.Failure("Can’t verify audio length.");
            if (start > 0) extractor.seekTo(start * 1000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
            var decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
            try {
                decoder.configure(format, null, null, 0);
                decoder.start();
                decode(extractor, decoder, new PcmSink() {
                    final byte[] block = new byte[30720];
                    int count;
                    int reported;
                    @Override void write(ByteBuffer data) {
                        while (!done && data.hasRemaining()) {
                            int n = Math.min(data.remaining(), block.length - count);
                            data.get(block, count, n);
                            count += n;
                            if (count == block.length) flush(false);
                        }
                    }
                    @Override void flush(boolean last) {
                        long end = Math.min(until, originMs + count / 32);
                        long from = Math.max(originMs, start);
                        if (end > from) labels.putAll(SoundAnalyzer.analyze(context, block, count, originMs, from, end));
                        int percent = progressPercent(start, until, end);
                        if (percent > reported) {
                            reported = percent;
                            progress.accept(percent);
                        }
                        done = end >= until;
                        originMs = end;
                        count = 0;
                    }
                });
            } finally {
                decoder.release();
            }
        } finally {
            extractor.release();
        }
        return labels;
    }

    private static void decode(MediaExtractor extractor, MediaCodec decoder, PcmSink chunks)
            throws IOException, InterruptedException, ExecutionException, AudioProcessor.UnhandledAudioFormatException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        PcmConverter converter = null;
        boolean inputEnded = false;
        long lastOutputMs = SystemClock.elapsedRealtime();
        while (true) {
            if (Thread.interrupted()) throw new InterruptedException();
            if (!inputEnded) {
                int input = decoder.dequeueInputBuffer(10_000);
                if (input >= 0) {
                    int bytes = extractor.readSampleData(decoder.getInputBuffer(input), 0);
                    inputEnded = bytes < 0;
                    decoder.queueInputBuffer(input, 0, inputEnded ? 0 : bytes,
                            inputEnded ? 0 : extractor.getSampleTime(),
                            inputEnded ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    if (!inputEnded) extractor.advance();
                }
            }
            int output = decoder.dequeueOutputBuffer(info, 10_000);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                if (converter != null) chunks.write(converter.finish());
                converter = new PcmConverter(decoder.getOutputFormat());
                lastOutputMs = SystemClock.elapsedRealtime();
            } else if (output >= 0) {
                boolean ended = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                if (info.size > 0 && (info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                    if (converter == null) converter = new PcmConverter(decoder.getOutputFormat(output));
                    chunks.setOrigin(info.presentationTimeUs);
                    ByteBuffer decoded = decoder.getOutputBuffer(output).order(ByteOrder.nativeOrder());
                    decoded.position(info.offset).limit(info.offset + info.size);
                    chunks.write(converter.convert(decoded));
                }
                decoder.releaseOutputBuffer(output, false);
                if (chunks.done) return;
                if (ended) {
                    if (converter != null) chunks.write(converter.finish());
                    if (!chunks.done) chunks.flush(true);
                    return;
                }
                lastOutputMs = SystemClock.elapsedRealtime();
            } else if (SystemClock.elapsedRealtime() - lastOutputMs >= DECODER_TIMEOUT_MS) {
                throw new EpisodeAudio.Failure("Can’t decode episode audio.");
            }
        }
    }

    private static final class PcmConverter {
        private final ChannelMixingAudioProcessor mixer = new ChannelMixingAudioProcessor();
        private final SonicAudioProcessor resampler = new SonicAudioProcessor();

        PcmConverter(MediaFormat format) throws AudioProcessor.UnhandledAudioFormatException {
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int encoding = format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
            AudioProcessor.AudioFormat input = new AudioProcessor.AudioFormat(
                    format.getInteger(MediaFormat.KEY_SAMPLE_RATE), channels, encoding);
            if (channels != 1) {
                float[] coefficients = new float[channels];
                java.util.Arrays.fill(coefficients, 1f / channels);
                mixer.putChannelMixingMatrix(new ChannelMixingMatrix(channels, 1, coefficients));
                input = mixer.configure(input);
                mixer.flush();
            }
            resampler.setOutputSampleRateHz(SAMPLE_RATE);
            resampler.configure(input);
            resampler.flush();
        }

        ByteBuffer convert(ByteBuffer input) {
            if (mixer.isActive()) {
                mixer.queueInput(input);
                input = mixer.getOutput();
            }
            if (!resampler.isActive()) return input;
            resampler.queueInput(input);
            return resampler.getOutput();
        }

        ByteBuffer finish() {
            if (!resampler.isActive()) return AudioProcessor.EMPTY_BUFFER;
            resampler.queueEndOfStream();
            return resampler.getOutput();
        }
    }

    private final class Chunks extends PcmSink {
        private final File pcm;
        private final EpisodeTranscript.Range target;
        private final long durationMs;
        private final long resumeMs;
        private boolean languageSaved;
        private LanguageSample intro = language == null ? new LanguageSample() : null;
        private final Segments segments;
        private final byte[] buffer = new byte[CHUNK_BYTES];
        private long chunkOffsetBytes;
        private int length;
        private boolean foundSpeech;
        private int lastPercent = -1;

        Chunks(File pcm, EpisodeTranscript.Range target, long durationMs, long resumeMs, Segments segments) {
            this.resumeMs = resumeMs;
            this.pcm = pcm;
            this.target = target;
            this.durationMs = durationMs;
            this.segments = segments;
        }

        void reportProgress(long processedMs) {
            long start = target == null ? 0 : target.startMs;
            long end = target == null ? durationMs : target.endMs;
            int next = progressPercent(start, end, processedMs);
            if (next > lastPercent) {
                lastPercent = next;
                percentage.accept(next);
            }
        }

        private void finishDetection() throws IOException, InterruptedException, ExecutionException {
            ByteBuffer sample = intro.speech();
            ByteBuffer original = intro.original();
            intro = null;
            if (sample.hasRemaining()) {
                try (FileOutputStream output = new FileOutputStream(pcm)) {
                    output.write(sample.array(), 0, sample.remaining());
                }
                SpeechLanguage.Detection detection = new SpeechLanguage.Detection();
                try {
                    recognizeOnce(pcm, 0, milliseconds(sample.remaining()), detection);
                    language = detection.result();
                } catch (ExecutionException unavailable) {
                    // Some recognition services reject language detection for file input.
                }
            }
            if (language == null) language = picker.choose();
            progress.accept("Transcribing in " + language.label + "…");
            writeAudio(original);
        }

        @Override void write(ByteBuffer data) throws IOException, InterruptedException, ExecutionException {
            if (intro != null) {
                if (!intro.collect(data, (bytes, from, end) -> SoundAnalyzer.predict(context, bytes, from, end))) return;
                finishDetection();
            }
            writeAudio(data);
        }

        private void writeAudio(ByteBuffer data) throws IOException, InterruptedException, ExecutionException {
            while (!done && data.hasRemaining()) {
                if (length == buffer.length) flush(false);
                if (done) return;
                int count = Math.min(data.remaining(), buffer.length - length);
                data.get(buffer, length, count);
                length += count;
            }
        }

        @Override void flush(boolean last) throws IOException, InterruptedException, ExecutionException {
            if (last && intro != null) finishDetection();
            if (done || length == 0) return;
            long chunkStartMs = originMs + milliseconds(chunkOffsetBytes);
            // Keep half the overlap on each side of a boundary as recognition context.
            long startMs = chunkOffsetBytes == 0 ? 0 : chunkStartMs + milliseconds(OVERLAP_BYTES / 2);
            long endMs = chunkStartMs + milliseconds(length - (last ? 0 : OVERLAP_BYTES / 2));
            if (!languageSaved && target == null) {
                segments.languageSelected(language);
                languageSaved = true;
            }
            if (lastPercent < 0) reportProgress(target == null ? 0 : target.startMs);
            if (target == null) {
                startMs = Math.max(startMs, resumeMs);
                if (endMs > startMs) {
                    transcribeChunk(chunkStartMs, startMs, endMs);
                    reportProgress(endMs);
                }
            } else {
                long start = Math.max(startMs, target.startMs);
                long end = Math.min(endMs, target.endMs);
                if (end > start) {
                    transcribeTarget(chunkStartMs, new EpisodeTranscript.Range(start, end));
                    reportProgress(end);
                }
                done = endMs >= target.endMs;
                if (done) return;
            }
            if (!last) {
                System.arraycopy(buffer, length - OVERLAP_BYTES, buffer, 0, OVERLAP_BYTES);
                chunkOffsetBytes += length - OVERLAP_BYTES;
                length = OVERLAP_BYTES;
            }
        }

        private void transcribeTarget(long originMs, EpisodeTranscript.Range range)
                throws IOException, InterruptedException, ExecutionException {
            Predicate<EpisodeTranscript.Range> audible = audibleRanges(originMs);
            saveRecoveredGap(range, retryFocusedGap(range, originMs, audible), audible);
        }

        private List<EpisodeTranscript.Word> retryFocusedGap(EpisodeTranscript.Range range, long originMs,
                Predicate<EpisodeTranscript.Range> audible)
                throws IOException, InterruptedException, ExecutionException {
            List<EpisodeTranscript.Word> recovered = new ArrayList<>();
            for (EpisodeTranscript.Range window : splitWindows(range, FOCUSED_WINDOW_MS)) {
                if (!audible.test(window)) continue;
                // Starting on either side of a pause can change which utterance the recognizer follows.
                List<EpisodeTranscript.Word> best = recognizeWindow(originMs, window, 0, 550);
                List<EpisodeTranscript.Word> shifted = recognizeWindow(originMs, window, 750, 0);
                if (RecognitionQuality.score(shifted) > RecognitionQuality.score(best)) best = shifted;
                shifted = recognizeWindow(originMs, window, 250, 550, true);
                if (RecognitionQuality.score(shifted) > RecognitionQuality.score(best)) best = shifted;
                recovered.addAll(best);
                if (target != null) reportProgress(window.endMs);
            }
            return recovered;
        }

        private void transcribeChunk(long originMs, long startMs, long endMs)
                throws IOException, InterruptedException, ExecutionException {
            SavedSegment saved = segments.load(startMs, endMs);
            List<EpisodeTranscript.Word> words = List.of();
            if (!saved.covered) {
                words = new ArrayList<>(recognizeRange(originMs, 0, length, false));
                // Retry at most two distinct six-second clips per chunk. Unknown
                // confidence is common on some devices and never triggers retries.
                long reviewedThrough = startMs;
                int retries = 0;
                for (int i = 1; i + 1 < words.size() && retries < 2; i++) {
                    var word = words.get(i);
                    if (word.positionMs < reviewedThrough || word.positionMs >= endMs
                            || !RecognitionQuality.low(word)) continue;
                    long from = word.positionMs - 3000, to = word.positionMs + 3000;
                    reviewedThrough = Math.min(endMs, to - 1000);
                    retries++;
                    try {
                        var retry = recognizeRange(originMs, byteOffset(from, originMs), byteOffset(to, originMs), false);
                        RecognitionQuality.refine(words, retry, word.positionMs, reviewedThrough);
                    } catch (IOException | ExecutionException unavailable) {
                        // Optional refinement must never lose the first pass.
                        break;
                    }
                }
            }
            TreeMap<Long, EpisodeTranscript.Word> known = new TreeMap<>();
            for (EpisodeTranscript.Word word : saved.words) known.put(word.positionMs, word);
            for (EpisodeTranscript.Word word : words) known.putIfAbsent(word.positionMs, word);
            List<EpisodeTranscript.Word> owned = new ArrayList<>(known.subMap(startMs, true, endMs, false).values());
            foundSpeech |= !owned.isEmpty();
            Predicate<EpisodeTranscript.Range> audible = audibleRanges(originMs);
            List<EpisodeTranscript.Range> gaps = missingPassages(startMs, endMs, owned, audible);
            if (!saved.covered || !gaps.isEmpty()) segments.save(startMs, endMs, gaps, words);
            for (EpisodeTranscript.Range gap : gaps) {
                List<EpisodeTranscript.Word> recovered = retryGap(gap, originMs, audible);
                List<EpisodeTranscript.Range> remaining = saveRecoveredGap(gap, recovered, audible);
                for (EpisodeTranscript.Range missed : remaining) {
                    saveRecoveredGap(missed, retryFocusedGap(missed, originMs, audible), audible);
                }
            }
        }

        private Predicate<EpisodeTranscript.Range> audibleRanges(long originMs) {
            return range -> hasActiveAudio(byteOffset(range.startMs, originMs), byteOffset(range.endMs, originMs));
        }

        private List<EpisodeTranscript.Range> saveRecoveredGap(EpisodeTranscript.Range gap,
                List<EpisodeTranscript.Word> recovered, Predicate<EpisodeTranscript.Range> audible)
                throws InterruptedException, ExecutionException {
            if (recovered.isEmpty()) return List.of(gap);
            foundSpeech = true;
            List<EpisodeTranscript.Range> remaining =
                    missingPassages(gap.startMs, gap.endMs, recovered, audible);
            segments.save(gap.startMs, gap.endMs, remaining, recovered);
            return remaining;
        }

        private List<EpisodeTranscript.Word> retryGap(EpisodeTranscript.Range gap, long originMs,
                Predicate<EpisodeTranscript.Range> audible)
                throws IOException, InterruptedException, ExecutionException {
            List<EpisodeTranscript.Word> recovered = new ArrayList<>();
            for (EpisodeTranscript.Range window : retryWindows(gap)) {
                if (!audible.test(window)) continue;
                recovered.addAll(recognizeWindow(originMs, window, RETRY_CONTEXT_MS, RETRY_CONTEXT_MS));
            }
            return recovered;
        }

        private List<EpisodeTranscript.Word> recognizeWindow(long originMs, EpisodeTranscript.Range window,
                long leadMs, long tailMs) throws IOException, InterruptedException, ExecutionException {
            return recognizeWindow(originMs, window, leadMs, tailMs, false);
        }

        private List<EpisodeTranscript.Word> recognizeWindow(long originMs, EpisodeTranscript.Range window,
                long leadMs, long tailMs, boolean boost) throws IOException, InterruptedException, ExecutionException {
            int from = byteOffset(window.startMs - leadMs, originMs);
            int to = byteOffset(window.endMs + tailMs, originMs);
            if (to <= from) return List.of();
            List<EpisodeTranscript.Word> owned = new ArrayList<>();
            for (EpisodeTranscript.Word word : recognizeRange(originMs, from, to, boost)) {
                if (word.positionMs >= window.startMs && word.positionMs < window.endMs) owned.add(word);
            }
            return owned;
        }

        private int byteOffset(long positionMs, long originMs) {
            return (int) Math.min(length, Math.max(0, (positionMs - originMs) * BYTES_PER_SECOND / 1000));
        }

        private List<EpisodeTranscript.Word> recognizeRange(long originMs, int from, int to, boolean boost)
                throws IOException, InterruptedException, ExecutionException {
            try (FileOutputStream output = new FileOutputStream(pcm)) {
                if (boost) output.write(RecognitionQuality.boost(buffer, from, to));
                else output.write(buffer, from, to - from);
            }
            return recognize(pcm, originMs + milliseconds(from), milliseconds(to - from));
        }

        private boolean hasActiveAudio(int from, int to) {
            int activeFrames = 0;
            long threshold = (long) ACTIVITY_RMS * ACTIVITY_RMS * (ACTIVITY_FRAME_BYTES / Short.BYTES);
            for (int frame = from; frame + ACTIVITY_FRAME_BYTES <= to; frame += ACTIVITY_FRAME_BYTES) {
                long sum = 0;
                for (int i = frame; i < frame + ACTIVITY_FRAME_BYTES; i += Short.BYTES) {
                    short sample = (short) ((buffer[i] & 0xff) | (buffer[i + 1] << 8));
                    sum += (long) sample * sample;
                }
                if (sum >= threshold && ++activeFrames >= MIN_ACTIVE_FRAMES) return true;
            }
            return false;
        }
    }

    static List<EpisodeTranscript.Range> retryWindows(EpisodeTranscript.Range gap) {
        return splitWindows(gap, MAX_RETRY_WINDOW_MS);
    }

    private static List<EpisodeTranscript.Range> splitWindows(EpisodeTranscript.Range gap, long maxWindowMs) {
        long duration = gap.endMs - gap.startMs;
        if (duration <= 0) return List.of();
        long count = (duration - 1) / maxWindowMs + 1;
        List<EpisodeTranscript.Range> windows = new ArrayList<>();
        for (long index = 0; index < count; index++) {
            windows.add(new EpisodeTranscript.Range(gap.startMs + duration * index / count,
                    gap.startMs + duration * (index + 1) / count));
        }
        return windows;
    }

    static List<EpisodeTranscript.Range> missingPassages(long startMs, long endMs,
            List<EpisodeTranscript.Word> words, Predicate<EpisodeTranscript.Range> activeAudio) {
        List<EpisodeTranscript.Range> gaps = new ArrayList<>();
        long cursor = startMs;
        for (EpisodeTranscript.Word word : words) {
            long minimum = cursor == startMs ? MIN_EDGE_GAP_MS : MIN_MISSING_PASSAGE_MS;
            if (word.positionMs - cursor >= minimum) {
                EpisodeTranscript.Range gap = new EpisodeTranscript.Range(cursor, word.positionMs);
                if (activeAudio.test(gap)) gaps.add(gap);
            }
            long wordEnd = word.endMs > word.positionMs ? word.endMs : word.positionMs + ESTIMATED_WORD_TAIL_MS;
            cursor = Math.max(cursor, wordEnd);
        }
        if (endMs - cursor >= (words.isEmpty() ? 500 : MIN_EDGE_GAP_MS)) {
            EpisodeTranscript.Range gap = new EpisodeTranscript.Range(cursor, endMs);
            if (activeAudio.test(gap)) gaps.add(gap);
        }
        return gaps;
    }

    private static long milliseconds(long bytes) {
        return bytes * 1000 / BYTES_PER_SECOND;
    }

    private static String elapsed(long ms) {
        long seconds = ms / 1000;
        return String.format(java.util.Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private List<EpisodeTranscript.Word> recognize(File audio, long offsetMs, long durationMs)
            throws ExecutionException, InterruptedException {
        for (int attempt = 1; attempt <= RECOGNITION_ATTEMPTS; attempt++) {
            try {
                return recognizeOnce(audio, offsetMs, durationMs, null);
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof MissingModel) {
                    if (modelRequested) throw new ExecutionException(new EpisodeAudio.Failure(
                            "The " + language.label + " speech model is unavailable."));
                    modelRequested = true;
                    downloadModel();
                    attempt--;
                    continue;
                }
                if (!(failure.getCause() instanceof RecognizerUnavailable)) throw failure;
                if (attempt < RECOGNITION_ATTEMPTS) Thread.sleep(RECOGNITION_RETRY_MS * attempt);
            }
        }
        return List.of();
    }

    private void downloadModel() throws InterruptedException, ExecutionException {
        progress.accept("Downloading the " + language.label + " speech model…");
        CompletableFuture<Void> ready = new CompletableFuture<>();
        String error = language.label + " download failed. Check speech settings.";
        main.post(() -> {
            try {
                SpeechRecognizer service = SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
                ready.whenComplete((value, failure) -> main.post(service::destroy));
                service.triggerModelDownload(new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.tag),
                        context.getMainExecutor(), new ModelDownloadListener() {
                    @Override public void onSuccess() { ready.complete(null); }
                    @Override public void onProgress(int percent) {}
                    @Override public void onScheduled() {
                        ready.completeExceptionally(new EpisodeAudio.Failure(
                                language.label + " download queued. Retry when ready."));
                    }
                    @Override public void onError(int code) {
                        ready.completeExceptionally(new EpisodeAudio.Failure(error));
                    }
                });
            } catch (RuntimeException ex) {
                ready.completeExceptionally(new EpisodeAudio.Failure(error));
            }
        });
        try {
            ready.get(2, java.util.concurrent.TimeUnit.MINUTES);
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new ExecutionException(new EpisodeAudio.Failure(error));
        } finally {
            ready.cancel(false);
        }
        progress.accept("Transcribing in " + language.label + "…");
    }

    private List<EpisodeTranscript.Word> recognizeOnce(File audio, long offsetMs, long durationMs,
            SpeechLanguage.Detection detection)
            throws ExecutionException, InterruptedException {
        CompletableFuture<List<EpisodeTranscript.Word>> result = new CompletableFuture<>();
        Recognition recognition = new Recognition(result, offsetMs, durationMs, detection);
        main.post(() -> recognition.start(audio));
        try {
            return result.get();
        } finally {
            if (!result.isDone()) main.post(() -> recognition.finish("Transcription interrupted."));
        }
    }

    private final class Recognition implements RecognitionListener {
        private final CompletableFuture<List<EpisodeTranscript.Word>> result;
        private final long offsetMs;
        private final long durationMs;
        private final List<EpisodeTranscript.Word> words = new ArrayList<>();
        private final Runnable timeout = () -> finish("Speech recognition timed out. Retry.");
        private SpeechRecognizer recognizer;
        private ParcelFileDescriptor input;

        private final SpeechLanguage.Detection detection;

        Recognition(CompletableFuture<List<EpisodeTranscript.Word>> result, long offsetMs, long durationMs,
                SpeechLanguage.Detection detection) {
            this.detection = detection;
            this.result = result;
            this.offsetMs = offsetMs;
            this.durationMs = durationMs;
        }

        void start(File pcm) {
            try {
                input = ParcelFileDescriptor.open(pcm, ParcelFileDescriptor.MODE_READ_ONLY);
                recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(context);
                recognizer.setRecognitionListener(this);
                Intent request = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, detection == null ? language.tag : "en-US")
                        .putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY)
                        .putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, input)
                        .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT);
                if (detection != null) request.putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_DETECTION, true);
                else {
                    request.putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_CONFIDENCE, true);
                    if (!hints.isEmpty()) request.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, hints);
                }
                recognizer.startListening(request);
                main.postDelayed(timeout, detection == null ? RECOGNITION_TIMEOUT_MS : 15000);
            } catch (IOException | RuntimeException failure) {
                finish("Can’t start speech recognition.");
            }
        }

        @Override public void onLanguageDetection(Bundle data) {
            if (detection != null && !result.isDone()
                    && data.getInt(SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL)
                    >= SpeechRecognizer.LANGUAGE_DETECTION_CONFIDENCE_LEVEL_CONFIDENT) {
                detection.accept(data.getString(SpeechRecognizer.DETECTED_LANGUAGE));
            }
        }

        private void addWords(Bundle results) {
            if (detection != null || result.isDone()) return;
            ArrayList<RecognitionPart> parts = results.getParcelableArrayList(
                    SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart.class);
            if (parts == null || parts.isEmpty()) {
                return;
            }
            long previous = words.isEmpty() ? -1 : words.get(words.size() - 1).positionMs - offsetMs;
            long[] times = new long[parts.size()];
            for (int i = 0; i < times.length; i++) times[i] = parts.get(i).getTimestampMillis();
            boolean[] keep = RecognitionQuality.validOffsets(times, previous, durationMs);
            for (int i = 0; i < times.length; i++) {
                if (!keep[i]) continue;
                RecognitionPart part = parts.get(i);
                String text = part.getFormattedText();
                if (text == null || text.isBlank()) text = part.getRawText();
                if (!text.isBlank()) words.add(new EpisodeTranscript.Word(offsetMs + times[i], -1,
                        text.strip(), part.getConfidenceLevel()));
            }
        }

        void finish(String error) {
            complete(error == null ? null : new EpisodeAudio.Failure(error));
        }

        private void complete(IOException error) {
            if (result.isDone()) return;
            main.removeCallbacks(timeout);
            if (recognizer != null) recognizer.destroy();
            if (input != null) {
                try {
                    input.close();
                } catch (IOException ignored) {
                    // The recognizer has finished consuming the descriptor.
                }
            }
            if (error == null) result.complete(words);
            else result.completeExceptionally(error);
        }

        @Override public void onSegmentResults(Bundle results) {
            addWords(results);
        }

        @Override public void onResults(Bundle results) {
            if (words.isEmpty()) addWords(results);
            finish(null);
        }

        @Override public void onEndOfSegmentedSession() { finish(null); }

        @Override public void onError(int error) {
            switch (error) {
                case SpeechRecognizer.ERROR_NO_MATCH:
                case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                    finish(null);
                    break;
                case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
                case SpeechRecognizer.ERROR_SERVER_DISCONNECTED:
                    complete(new RecognizerUnavailable());
                    break;
                case SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE:
                case SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED:
                    complete(new MissingModel());
                    break;
                case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                    finish("Allow audio access for speech recognition.");
                    break;
                default:
                    finish("On-device recognition failed (code " + error + "). Try again.");
            }
        }

        @Override public void onReadyForSpeech(Bundle params) {}
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float rms) {}
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onPartialResults(Bundle partialResults) {}
        @Override public void onEvent(int eventType, Bundle params) {}
    }
}
