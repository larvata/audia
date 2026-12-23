package local.scribe.livetranscript;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTimestamp;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognitionPart;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

public final class PlaybackTranscriptService extends Service {
    private static final String START = "local.scribe.livetranscript.START";
    private static final String STOP = "local.scribe.livetranscript.STOP";
    private static final String CONSENT_RESULT = "consentResult";
    private static final String EPISODE_ID = "episodeId";
    private static final String CHANNEL = "playback_transcription";
    private static final String TAG = "PlaybackTranscript";
    private static final int NOTIFICATION_ID = 1;
    private static final int SAMPLE_RATE = AudioAlignment.SAMPLE_RATE;
    private static final long MIN_SESSION_MS = 3_000;
    private static final long MAX_SESSION_MS = 7_500;
    private static final int QUIET_FRAMES = SAMPLE_RATE / 4;
    private static final int QUIET_RMS = 140;
    private static final int MAX_PENDING_CHUNKS = 80;
    private static final int READ_BYTES = 1_600;
    private static final int FINISH_TIMEOUT_MILLIS = 10000;

    private static final ExecutorService STORAGE = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "antennapod-transcript-storage"));
    // fileRunning serializes jobs. A dedicated thread lets Stop interrupt only its own job.
    private static Thread fileWorker;
    private static volatile boolean stoppingFile;

    private static void runFileJob(Runnable work) {
        stoppingFile = false;
        fileWorker = new Thread(work, "audia-file-transcription");
        fileWorker.start();
    }
    private static TranscriptStore store;
    private static PlaybackTranscriptService visibleService;
    private static String fileEpisodeId;
    private static String fileMessage;
    private static boolean fileRunning;
    private static boolean scanningFile;
    private static final String DOWNLOADING = "Downloading episode…";
    private static int fileProgressPercent = -1;

    static final class Snapshot {
        final String status;
        final EpisodeTranscript.Display transcript;
        final AntennaPodPlayback.EpisodeDetails episode;
        final EpisodeTranscript.Draft draft;
        final boolean active;
        final boolean finishing;
        final boolean saveFailed;
        final boolean canClear;
        final boolean clearing;
        final boolean fileRunning;
        final String fileMessage;
        final boolean downloading;
        final int fileProgressPercent;
        final int scanPercent;

        Snapshot(String status, EpisodeTranscript.Display transcript, AntennaPodPlayback.EpisodeDetails episode,
                EpisodeTranscript.Draft draft, boolean active, boolean finishing, boolean saveFailed,
                boolean canClear, boolean clearing, boolean fileRunning, String fileMessage, int fileProgressPercent, int scanPercent) {
            this.status = status;
            this.transcript = transcript;
            this.episode = episode;
            this.draft = draft;
            this.active = active;
            this.finishing = finishing;
            this.saveFailed = saveFailed;
            this.canClear = canClear;
            this.clearing = clearing;
            this.fileRunning = fileRunning;
            this.fileMessage = fileMessage;
            this.downloading = fileRunning && DOWNLOADING.equals(fileMessage);
            this.fileProgressPercent = fileProgressPercent;
            this.scanPercent = scanPercent;
        }
    }

    private static Snapshot latest = new Snapshot("Load an episode in AntennaPod.", EpisodeTranscript.Display.EMPTY,
            AntennaPodPlayback.EpisodeDetails.EMPTY, null, false, false, false, false, false, false, null, -1, -1);

    static Snapshot latest() {
        return latest;
    }

    static Intent startIntent(Context context, Intent consent, String episodeId) {
        return new Intent(context, PlaybackTranscriptService.class)
                .setAction(START).putExtra(CONSENT_RESULT, consent).putExtra(EPISODE_ID, episodeId);
    }

    // Tokens guard the active player. Automatic lookup requires a positive duration.
    static final class XLive {
        final android.media.session.MediaSession.Token token;
        final String title;
        final long duration;
        EpisodeTranscript text = new EpisodeTranscript("x-live");
        String linkedGroup;
        boolean pendingLink;

        boolean hasSourceLink() {
            return pendingLink || text.episodeId.equals(linkedGroup);
        }
        List<TranscriptStore.SpaceChoice> choices = List.of();
        boolean loading;
        boolean choose;
        // The choices may belong to this recording, but the user has to confirm it.
        boolean offered;
        // The text came from a live Space and does not follow this player's timeline.
        boolean detached;
        String warning = "";
        int revision;
        EpisodeTranscript.Draft draft;
        String message = "";
        boolean running;
        boolean stopping;

        final String mediaKey;
        SpeechLanguage language;

        XLive(Intent request) {
            mediaKey = request.getStringExtra("mediaKey");
            token = request.getParcelableExtra("xToken", android.media.session.MediaSession.Token.class);
            title = request.getStringExtra("xTitle");
            duration = request.getLongExtra("xDuration", 0);
        }

        boolean matches(XPlayback source) {
            return source.available() && token != null && token.equals(source.token())
                    && Objects.equals(mediaKey, source.mediaKey()) && duration == source.duration()
                    && (LiveSpace.KEY.equals(mediaKey) ? LiveSpace.sameSpace(title, source.title(), running || text.hasSpeech())
                    : Objects.equals(title, source.title()));
        }
    }

    private static final long LIVE_OFFER_MILLIS = java.util.concurrent.TimeUnit.DAYS.toMillis(30);

    // The recorder stays attached to its own session when the user browses another player.
    private static XLive live;
    private static final java.util.Map<String, XLive> pages = new java.util.HashMap<>();

    static boolean capturing() { return live != null && live.running; }

    static XLive pageFor(XPlayback source) {
        if (!source.available()) return null;
        XLive page = pages.get(source.packageName());
        return page != null && page.matches(source) ? page : null;
    }

    static boolean keepsSpace() {
        XLive page = pages.get(SourcePager.CHROME);
        return page != null && (page.running || page.loading || page.text.hasSpeech());
    }

    // Keep the last Space readable after Chrome closes its player or shows a stopped replacement.
    static XLive endedSpace(XPlayback source) {
        if (!keepsSpace()) return null;
        XLive page = pages.get(SourcePager.CHROME);
        if (!source.available()) return page;
        return SourcePager.CHROME.equals(source.packageName()) && page.duration <= 0
                && !source.playing() && !page.matches(source) ? page : null;
    }

    void prepareSpace(XPlayback source) {
        if (pageFor(source) != null) return;
        XLive page = new XLive(source.captureRequest());
        pages.put(source.packageName(), page);
        if (page.duration > 0) findSpaces(page, false);
    }

    void matchingTranscripts(long duration, String key, Consumer<List<TranscriptStore.SpaceChoice>> callback) {
        STORAGE.execute(() -> {
            try {
                var matches = store.spaces(duration, key, false);
                main.post(() -> callback.accept(matches));
            } catch (RuntimeException failure) {
                main.post(() -> callback.accept(null));
            }
        });
    }

    private static void linkSaved(String group, boolean consumedPending) {
        for (XLive page : pages.values()) {
            if (!page.text.episodeId.equals(group)) continue;
            page.linkedGroup = group;
            if (consumedPending) page.pendingLink = false;
            if (visibleService != null) visibleService.refreshMetadata();
            return;
        }
    }

    void saveSourceLink(long duration, String key, String group, String url, Consumer<Boolean> callback) {
        STORAGE.execute(() -> {
            try {
                store.saveSourceLink(duration, key, group, url);
                main.post(() -> {
                    if (group != null) linkSaved(group, false);
                    else {
                        for (XLive page : pages.values()) {
                            if (key.equals(page.mediaKey) && duration == page.duration) page.pendingLink = true;
                        }
                        if (visibleService != null) visibleService.refreshMetadata();
                    }
                    callback.accept(true);
                });
            } catch (RuntimeException failure) {
                main.post(() -> callback.accept(false));
            }
        });
    }

    void findSpaces(XLive target, boolean ask) {
        if (target == null || !pages.containsValue(target) || target.running || target.loading) return;
        int revision = ++target.revision;
        target.loading = true;
        target.choose = false;
        STORAGE.execute(() -> {
            try {
                var matches = store.spaces(target.duration, target.mediaKey, ask);
                boolean identify = !ask && LiveSpace.KEY.equals(target.mediaKey);
                var match = !identify ? new LiveSpace.Match(matches, true)
                        : !matches.isEmpty() ? LiveSpace.recording(target.title, matches)
                        : new LiveSpace.Match(LiveSpace.offers(target.title,
                                store.liveSpaces(System.currentTimeMillis() - LIVE_OFFER_MILLIS)), false);
                var choices = match.choices;
                boolean offered = !match.certain;
                boolean pendingLink = store.hasPendingLink(target.mediaKey, target.duration);
                var saved = !ask && !offered && choices.size() == 1 ? store.loadSpace(choices.get(0).group) : null;
                main.post(() -> {
                    if (!pages.containsValue(target) || target.revision != revision) return;
                    target.loading = false;
                    target.choices = choices;
                    target.offered = offered;
                    target.pendingLink = pendingLink;
                    target.choose = !choices.isEmpty() && saved == null;
                    if (saved != null) {
                        target.text = saved;
                        target.detached = false;
                        target.linkedGroup = choices.get(0).url == null ? null : saved.episodeId;
                        target.language = choices.get(0).language;
                    }
                    if (ask && choices.isEmpty()) target.message = "No saved transcripts found.";
                    if (visibleService != null) visibleService.refreshMetadata();
                });
            } catch (RuntimeException e) {
                spaceLoadFailed(target, revision);
            }
        });
    }

    void chooseSpace(XLive target, TranscriptStore.SpaceChoice choice) {
        if (!pages.containsValue(target) || target.running || target.loading || !target.choices.contains(choice)) return;
        target.choose = false;
        target.loading = true;
        refreshMetadata();
        int revision = ++target.revision;
        STORAGE.execute(() -> {
            try {
                EpisodeTranscript saved = store.loadSpace(choice.group);
                boolean linked = store.hasSpaceLink(choice.group);
                main.post(() -> {
                    if (!pages.containsValue(target) || revision != target.revision) return;
                    target.text = saved;
                    target.detached = LiveSpace.detached(choice.duration, target.duration);
                    target.linkedGroup = linked ? choice.group : null;
                    target.language = choice.language;
                    target.loading = false;
                    target.warning = "";
                    target.message = "";
                    if (visibleService != null) visibleService.refreshMetadata();
                });
            } catch (RuntimeException e) {
                spaceLoadFailed(target, revision);
            }
        });
    }

    private void spaceLoadFailed(XLive target, int revision) {
        main.post(() -> {
            if (!pages.containsValue(target) || revision != target.revision) return;
            target.loading = false;
            target.message = "Can’t load transcripts.";
            if (visibleService != null) visibleService.refreshMetadata();
        });
    }

    private void spaceWrite(XLive target, Runnable operation) {
        STORAGE.execute(() -> {
            try {
                operation.run();
            } catch (RuntimeException failure) {
                Log.w(TAG, "Space cache update failed", failure);
                main.post(() -> {
                    target.warning = "Can’t save transcript.";
                    if (visibleService != null) visibleService.refreshMetadata();
                });
            }
        });
    }

    void freshSpace(XLive target) {
        if (target == null || target != live || session == null || session.x == null || session.finishing) return;
        session.discardRecognition();
        session.lastCapturedChunk = null;
        session.startRun(true);
        session.publish("Listening for audio…");
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final LocalBinder binder = new LocalBinder();
    private final Set<Consumer<Snapshot>> listeners = new LinkedHashSet<>();
    private Session session;
    private Intent pendingStart;
    private final Runnable connectionTimeout =
            () -> cancelPendingStart("Can’t reach AntennaPod. Try again.");
    private AntennaPodPlayback playback;
    private EpisodeTranscript transcript;
    private String idleStatus;
    private long episodeDurationMs;
    private String requestedEpisodeId;
    private String clearingEpisodeId;
    private long loadVersion;
    private boolean loadFailed;
    private boolean saveFailed;
    private boolean destroyed;

    final class LocalBinder extends Binder {
        PlaybackTranscriptService service() {
            return PlaybackTranscriptService.this;
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        visibleService = this;
        if (store == null) store = new TranscriptStore(getApplicationContext());
        connect();
    }

    private void connect() {
        if (playback != null) playback.close();
        idleStatus = null;
        try {
            playback = new AntennaPodPlayback(this, this::playbackChanged, this::refreshMetadata);
        } catch (RuntimeException failure) {
            playback = null;
            idleStatus = "Install or update AntennaPod.";
            Log.w(TAG, idleStatus, failure);
        }
        playbackChanged();
    }

    private void refreshMetadata() {
        publish(latest.status, latest.draft, latest.active, latest.finishing);
    }

    private void playbackChanged() {
        AntennaPodPlayback.Sample sample = playback == null ? null : playback.sample();
        if (session != null && session.x != null) {
            if (sample != null && sample.playing) requestStop();
        } else if (session != null) {
            if (sample == null || !session.episode.episodeId.equals(sample.episodeId)) {
                session.finish("Episode changed or disconnected. Restart capture.");
            } else if (!sample.local) {
                session.finish("Play on this phone, then retry.");
            } else {
                session.rotate();
                if (!session.finishing && !sample.playing) session.publish("Waiting for AntennaPod playback…");
            }
        }
        loadEpisode(sample);
        if (pendingStart != null) {
            if (sample != null && sample.episodeId != null) startPendingCapture(sample);
            return;
        }
        if (session != null) {
            refreshMetadata();
        } else {
            String message = loadFailed ? "Can’t load transcript. Reopen Audia."
                    : requestedEpisodeId != null && transcript == null ? "Loading saved transcript…" : idleStatus;
            if (message == null) {
                message = playback == null ? "AntennaPod is unavailable."
                        : sample == null || sample.episodeId == null ? playback.status()
                        : !sample.local ? "Play on this phone."
                        : "";
            }
            publish(message, false, false);
        }
    }

    String soundScanStatus() {
        if (latest.scanPercent >= 0) return "Scanning sounds · " + latest.scanPercent + "%";
        if (transcript == null || fileRunning || !transcript.transcriptionFinished(episodeDurationMs)) return null;
        return transcript.soundScanStatus();
    }

    boolean needsSoundScan(String id) {
        return transcript != null && transcript.episodeId.equals(id) && transcript.needsSoundScan(episodeDurationMs);
    }

    boolean hasCachedAudio(String id) {
        return LocalTranscriber.cachedEpisode(this, id).length() > 0;
    }

    boolean scanSounds(String id, android.net.Uri shared) {
        if (!needsSoundScan(id) || episodeDurationMs <= 0 || fileRunning || session != null
                || pendingStart != null || clearingEpisodeId != null || playback == null) return false;
        var sample = playback.sample();
        if (sample == null || !id.equals(sample.episodeId)) return false;
        String url = playback.episodeAudioUrl(id);
        boolean cached = shared == null && hasCachedAudio(id);
        if (!cached && shared == null && url == null) return false;
        long duration = episodeDurationMs;
        long end = Math.min(duration, transcript.savedAudioEnd());
        long start = transcript.scanResumePoint();
        Context context = getApplicationContext();
        beginFileTranscription(id);
        runFileJob(() -> {
            java.io.File temporary = null;
            try {
                java.io.File source = LocalTranscriber.cachedEpisode(context, id);
                if (!cached) {
                    temporary = java.io.File.createTempFile("sound-scan-", ".audio", context.getCacheDir());
                    source = temporary;
                    if (shared == null) {
                        EpisodeAudio.download(url, source, percent -> main.post(() -> updateFileProgress(percent)));
                    } else {
                        main.post(() -> updateFileMessage("Reading shared audio…"));
                        EpisodeAudio.copy(context.getContentResolver().openInputStream(shared), -1, source, ignored -> {});
                    }
                }
                scanFile(context, id, source, duration, start, end);
            } catch (Exception failure) {
                String message = failure instanceof EpisodeAudio.Failure ? failure.getMessage()
                        : "Sound scan failed. Check the audio.";
                main.post(() -> {
                    if (!stoppingFile && failure instanceof LocalTranscriber.DurationMismatch) mismatchEpisode = id;
                    finishFileTranscription(null, message);
                });
            } finally {
                if (temporary != null) temporary.delete();
            }
        });
        return true;
    }

    private void scanFile(Context context, String id, java.io.File audio, long duration, long start, long end)
            throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        main.post(() -> {
            if (stoppingFile) return;
            scanningFile = true;
            updateFileMessage("Scanning sounds…");
            updateFileProgress(0);
        });
        var labels = LocalTranscriber.labelCached(context, audio, duration, start, end,
                percent -> main.post(() -> updateFileProgress(percent)));
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        EpisodeTranscript updated = STORAGE.submit(() -> {
            store.saveSounds(id, labels);
            return store.load(id);
        }).get();
        main.post(() -> finishFileTranscription(updated, ""));
    }

    private void loadEpisode(AntennaPodPlayback.Sample sample) {
        String episodeId = sample == null ? null : sample.episodeId;
        episodeDurationMs = sample == null ? 0 : sample.durationMs;
        if (Objects.equals(requestedEpisodeId, episodeId)) return;

        requestedEpisodeId = episodeId;
        transcript = null;
        loadFailed = false;
        long version = ++loadVersion;
        if (episodeId == null) return;

        STORAGE.execute(() -> {
            try {
                EpisodeTranscript restored = store.load(episodeId);
                main.post(() -> {
                    if (destroyed || version != loadVersion) return;
                    transcript = restored;
                    playbackChanged();
                });
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not read the saved transcript", failure);
                main.post(() -> {
                    if (destroyed || version != loadVersion) return;
                    loadFailed = true;
                    playbackChanged();
                });
            }
        });
    }

    private void saveTranscript(String episodeId, EpisodeTranscript.Change change, EpisodeTranscript.Range captured) {
        if ("x-live".equals(episodeId) || (change == null && captured == null)) return;
        if (episodeId.startsWith("space:")) {
            spaceWrite(live, () -> {
                if (store.save(episodeId, change, captured)) main.post(() -> linkSaved(episodeId, true));
            });
            return;
        }
        STORAGE.execute(() -> {
            try {
                store.save(episodeId, change, captured);
            } catch (RuntimeException initialFailure) {
                try {
                    store.save(episodeId, change, captured);
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Could not save the transcript", failure);
                    main.post(() -> {
                        if (destroyed) return;
                        saveFailed = true;
                        refreshMetadata();
                    });
                }
            }
        });
    }

    AntennaPodPlayback.Sample playbackSample() {
        return playback == null ? null : playback.sample();
    }

    PendingIntent podcastActivity() {
        return playback == null ? null : playback.sessionActivity();
    }

    // Capture the job identity while showing the dialog. A later confirmation must never
    // stop a replacement job, even if the user restarted the same episode.
    Runnable stopAction(XLive page, String episodeId) {
        if (page == null && fileBusy(episodeId)) {
            Thread worker = fileWorker;
            if (worker == null || stoppingFile) return null;
            return () -> {
                if (fileWorker != worker || !fileRunning || stoppingFile) return;
                stoppingFile = true;
                updateFileMessage("Stopping transcription…");
                worker.interrupt();
            };
        }
        Session current = session;
        if (current == null || current.finishing) return null;
        if (current.x != null ? page != live : !current.episode.episodeId.equals(episodeId)) return null;
        return () -> {
            if (session == current) requestStop();
        };
    }

    void togglePlayback() {
        if (playback != null) playback.togglePlayback();
    }

    boolean hasEpisodeAudio() {
        return transcript != null && playback != null && playback.episodeAudioUrl(transcript.episodeId) != null;
    }

    private static boolean fileBusy(String episodeId) {
        return fileRunning && Objects.equals(fileEpisodeId, episodeId);
    }

    private String availableAudioUrl() {
        if (fileRunning || transcript == null || playback == null || session != null
                || pendingStart != null || clearingEpisodeId != null) return null;
        return playback.episodeAudioUrl(transcript.episodeId);
    }

    private void beginFileTranscription(String episodeId) {
        mismatchEpisode = null;
        mismatchShown = false;
        fileEpisodeId = episodeId;
        fileRunning = true;
        fileProgressPercent = -1;
        updateFileMessage(DOWNLOADING);
    }

    private static void updateFileMessage(String message) {
        if (DOWNLOADING.equals(fileMessage)) fileProgressPercent = -1;
        fileMessage = message;
        if (visibleService != null) visibleService.refreshMetadata();
    }

    private static void updateFileProgress(int percent) {
        fileProgressPercent = percent;
        if (visibleService != null) visibleService.refreshMetadata();
    }

    private static CompletableFuture<SpeechLanguage> pendingLanguage;

    static CompletableFuture<SpeechLanguage> languageChoice(String episodeId) {
        return fileBusy(episodeId) ? pendingLanguage : null;
    }

    private SpeechLanguage askLanguage() throws EpisodeAudio.Failure, InterruptedException, ExecutionException {
        CompletableFuture<SpeechLanguage> choice = new CompletableFuture<>();
        main.post(() -> {
            pendingLanguage = choice;
            updateFileMessage("Choose the episode language.");
        });
        try {
            SpeechLanguage selected = choice.get(5, TimeUnit.MINUTES);
            if (selected == null) throw new EpisodeAudio.Failure("Transcription cancelled.");
            return selected;
        } catch (TimeoutException timeout) {
            throw new EpisodeAudio.Failure("Language selection timed out. Try again.");
        } finally {
            main.post(() -> {
                if (pendingLanguage == choice) pendingLanguage = null;
            });
        }
    }

    private static String mismatchEpisode;
    private static boolean mismatchShown;

    boolean hasMismatch(String episodeId) {
        return episodeId != null && episodeId.equals(mismatchEpisode);
    }

    boolean takeMismatch(String episodeId) {
        if (mismatchShown || !hasMismatch(episodeId)) return false;
        mismatchShown = true;
        return true;
    }

    boolean transcribeLocally(String expectedEpisodeId, EpisodeTranscript.Range target, SpeechLanguage language) {
        return transcribeLocally(expectedEpisodeId, target, language, null);
    }

    boolean transcribeLocally(String expectedEpisodeId, EpisodeTranscript.Range target, SpeechLanguage language,
            android.net.Uri shared) {
        String url = availableAudioUrl();
        if (url == null) return false;
        String episodeId = transcript.episodeId;
        if (expectedEpisodeId != null && !expectedEpisodeId.equals(episodeId)) return false;
        if (target != null && (!episodeId.equals(expectedEpisodeId)
                || transcript.gaps(episodeDurationMs).stream().noneMatch(gap ->
                        gap.startMs <= target.startMs && target.endMs <= gap.endMs))) return false;
        if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) {
            fileEpisodeId = episodeId;
            updateFileMessage("On-device recognition unavailable.");
            return true;
        }
        Context context = getApplicationContext();
        var preferences = context.getSharedPreferences("episodeLanguages", MODE_PRIVATE);
        var remaining = transcript.display(episodeDurationMs).remainingAudio();
        boolean resume = target != null && remaining != null && target.startMs == remaining.startMs
                && target.endMs == remaining.endMs;
        String previous = preferences.getString(episodeId, null);
        SpeechLanguage selected = resume && previous != null ? SpeechLanguage.valueOf(previous) : language;
        long playbackDurationMs = episodeDurationMs;
        var details = playback.episodeDetails();
        var hints = RecognitionQuality.hints(details.podcastName, details.episodeTitle);
        boolean gapOnly = target != null && !resume;
        boolean scanAfterGap = !gapOnly || transcript.transcriptionFinished(playbackDurationMs);
        long scanStart = gapOnly ? target.startMs : resume ? Math.min(transcript.scanResumePoint(), target.startMs) : 0;
        beginFileTranscription(episodeId);
        runFileJob(() -> {
            try {
                LocalTranscriber transcriber = new LocalTranscriber(context,
                        message -> main.post(() -> updateFileMessage(message)),
                        percent -> main.post(() -> updateFileProgress(percent)), this::askLanguage, hints);
                var audio = transcriber.transcribe(episodeId, url, shared, playbackDurationMs, resume ? null : target,
                        resume ? target.startMs : 0, selected, new LocalTranscriber.Segments() {
                    @Override public void languageSelected(SpeechLanguage detected) {
                        preferences.edit().putString(episodeId, detected.name()).apply();
                    }

                    @Override public LocalTranscriber.SavedSegment load(long startMs, long endMs)
                            throws ExecutionException, InterruptedException {
                        return STORAGE.submit(() -> new LocalTranscriber.SavedSegment(
                                store.isCovered(episodeId, startMs, endMs),
                                store.readWords(episodeId, startMs, endMs))).get();
                    }

                    @Override public void save(long startMs, long endMs, List<EpisodeTranscript.Range> gaps,
                            List<EpisodeTranscript.Word> words)
                            throws ExecutionException, InterruptedException {
                        EpisodeTranscript updated = STORAGE.submit(
                                () -> store.saveLocal(episodeId, startMs, endMs, gaps, words)).get();
                        if (updated != null) main.post(() -> showFileTranscript(updated));
                    }
                });
                try {
                    if (scanAfterGap) {
                        scanFile(context, episodeId, audio, playbackDurationMs, scanStart,
                                gapOnly ? target.endMs : playbackDurationMs);
                    } else {
                        main.post(() -> finishFileTranscription(null, ""));
                    }
                } catch (InterruptedException stopped) {
                    throw stopped;
                } catch (Exception scanFailure) {
                    Log.w(TAG, "Sound scan failed", scanFailure);
                    main.post(() -> finishFileTranscription(null, "Transcript saved. Sound scan failed."));
                } finally {
                    audio.delete();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                main.post(() -> finishFileTranscription(null, "Local transcription interrupted."));
            } catch (Exception failure) {
                Throwable cause = failure instanceof ExecutionException ? failure.getCause() : failure;
                Log.w(TAG, "Local transcription failed (" + cause.getClass().getSimpleName() + ")");
                String message = cause instanceof EpisodeAudio.Failure ? cause.getMessage()
                        : "Transcription failed. Check the audio.";
                main.post(() -> {
                    if (!stoppingFile && cause instanceof LocalTranscriber.DurationMismatch) mismatchEpisode = episodeId;
                    finishFileTranscription(null, message);
                });
            }
        });
        return true;
    }

    boolean transcribeWithGemini(String key, SpeechLanguage language) {
        String url = availableAudioUrl();
        if (url == null) return false;
        String episodeId = transcript.episodeId;
        long durationMs = episodeDurationMs;
        Context context = getApplicationContext();
        beginFileTranscription(episodeId);

        runFileJob(() -> {
            try {
                GeminiTranscriber transcriber = new GeminiTranscriber(key,
                        message -> main.post(() -> updateFileMessage(message)),
                        percent -> main.post(() -> updateFileProgress(percent)));
                GeminiTranscriber.Result result = transcriber.transcribe(context.getCacheDir(), url, language);
                STORAGE.execute(() -> {
                    if (stoppingFile) main.post(() -> finishFileTranscription(null, null));
                    else saveGeminiResult(episodeId, durationMs, result);
                });
            } catch (GeminiTranscriber.Failure failure) {
                if (failure.rejectedKey) new GeminiCredentials(context).clear();
                main.post(() -> finishFileTranscription(null, failure.getMessage()));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                main.post(() -> finishFileTranscription(null, "Gemini transcription was interrupted."));
            } catch (Exception failure) {
                Log.w(TAG, "Gemini transcription failed (" + failure.getClass().getSimpleName() + ")");
                main.post(() -> finishFileTranscription(null, "Gemini failed. Check your connection."));
            }
        });
        return true;
    }

    private void saveGeminiResult(String episodeId, long durationMs, GeminiTranscriber.Result result) {
        try {
            EpisodeTranscript updated = store.load(episodeId);
            long startMs = result.firstMs <= 5000 ? 0 : result.firstMs;
            long endMs = result.endMs;
            if (durationMs >= endMs && durationMs - endMs <= 5000) endMs = durationMs;
            store.save(episodeId, updated.merge(startMs, endMs, result.words), null);
            main.post(() -> finishFileTranscription(updated, ""));
        } catch (RuntimeException failure) {
            Log.w(TAG, "Could not save the Gemini transcript", failure);
            main.post(() -> finishFileTranscription(null, "Can’t save Gemini transcript."));
        }
    }

    private static void finishFileTranscription(EpisodeTranscript updated, String message) {
        fileWorker = null;
        if (stoppingFile) {
            // A commit may have finished after its worker was interrupted waiting for storage.
            String id = fileEpisodeId;
            STORAGE.execute(() -> {
                EpisodeTranscript saved = null;
                try {
                    saved = store.load(id);
                } catch (RuntimeException failure) {
                    Log.w(TAG, "Could not reload stopped transcript", failure);
                }
                EpisodeTranscript restored = saved;
                new Handler(Looper.getMainLooper()).post(() -> {
                    stoppingFile = false;
                    finishFileTranscription(restored, "");
                });
            });
            return;
        }
        fileRunning = false;
        scanningFile = false;
        fileProgressPercent = -1;
        fileMessage = message;
        showFileTranscript(updated);
    }

    private static void showFileTranscript(EpisodeTranscript updated) {
        PlaybackTranscriptService service = visibleService;
        if (service == null) return;
        if (updated != null && updated.episodeId.equals(service.requestedEpisodeId)) {
            service.loadVersion++;
            service.transcript = updated;
            service.loadFailed = false;
            service.playbackChanged();
        } else {
            service.refreshMetadata();
        }
    }

    void clearTranscript(String episodeId) {
        if (clearingEpisodeId != null || fileBusy(episodeId) || transcript == null || !transcript.episodeId.equals(episodeId)
                || !transcript.hasFinalizedCoverage() || latest.finishing) return;
        EpisodeTranscript previous = transcript;
        if (episodeId.equals(fileEpisodeId) && !fileRunning) fileMessage = null;
        clearingEpisodeId = episodeId;
        if (session != null && session.episode == previous) session.discardRecognition();
        refreshMetadata();
        STORAGE.execute(() -> {
            try {
                store.clear(episodeId);
                LocalTranscriber.cachedEpisode(this, episodeId).delete();
                getSharedPreferences("episodeLanguages", MODE_PRIVATE).edit().remove(episodeId).apply();
                main.post(() -> completeClear(episodeId, true));
            } catch (RuntimeException failure) {
                Log.w(TAG, "Could not clear the saved transcript", failure);
                main.post(() -> completeClear(episodeId, false));
            }
        });
    }

    private void completeClear(String episodeId, boolean cleared) {
        if (destroyed) return;
        clearingEpisodeId = null;
        if (!episodeId.equals(requestedEpisodeId)) {
            refreshMetadata();
            return;
        }
        if (!cleared) {
            publish("Can’t clear transcript. Try again.", latest.draft, latest.active, latest.finishing);
            return;
        }
        loadVersion++;
        transcript = new EpisodeTranscript(episodeId);
        loadFailed = false;
        if (session != null && episodeId.equals(session.episode.episodeId)) {
            session.episode = transcript;
            session.recognizeAfterNanos = System.nanoTime();
            session.publish(session.status);
        } else {
            refreshMetadata();
        }
    }

    boolean replay(String episodeId, long positionMs, EpisodeTranscript.Range gap) {
        boolean recoveringGap = gap != null && session != null && session.x == null && !session.finishing;
        if (playback == null || !playback.replay(episodeId, positionMs, recoveringGap)) return false;
        if (gap != null && transcript != null && transcript.episodeId.equals(episodeId)) {
            saveTranscript(episodeId, transcript.preserveTappedGap(gap), null);
        }
        return true;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    void addListener(Consumer<Snapshot> listener) {
        if (listeners.add(listener)) listener.accept(latest);
    }

    void removeListener(Consumer<Snapshot> listener) {
        listeners.remove(listener);
    }

    private void publish(String status, boolean active, boolean finishing) {
        publish(status, null, active, finishing);
    }

    private void publish(String status, EpisodeTranscript.Draft draft, boolean active, boolean finishing) {
        EpisodeTranscript.Display text = transcript == null ? EpisodeTranscript.Display.EMPTY : transcript.display(episodeDurationMs);
        AntennaPodPlayback.EpisodeDetails episode = playback == null
                ? AntennaPodPlayback.EpisodeDetails.EMPTY : playback.episodeDetails();
        boolean clearing = clearingEpisodeId != null;
        boolean canClear = transcript != null && transcript.hasFinalizedCoverage() && !clearing && !finishing
                && !fileBusy(transcript.episodeId);
        String fileStatus = requestedEpisodeId != null && requestedEpisodeId.equals(fileEpisodeId) ? fileMessage : null;
        int percent = fileBusy(requestedEpisodeId) ? fileProgressPercent : -1;
        Snapshot snapshot = new Snapshot(status, text, episode, draft, active, finishing, saveFailed,
                canClear, clearing, fileRunning, fileStatus, percent, scanningFile && fileBusy(requestedEpisodeId) ? Math.max(0, percent) : -1);
        latest = snapshot;
        for (Consumer<Snapshot> listener : List.copyOf(listeners)) {
            listener.accept(snapshot);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            if (session == null && pendingStart == null) stopSelf(startId);
            else requestStop();
            return START_NOT_STICKY;
        }
        if (intent == null || !START.equals(intent.getAction())) {
            stopSelf(startId);
            return START_NOT_STICKY;
        }
        if (session != null || pendingStart != null) return START_NOT_STICKY;

        pendingStart = intent;
        try {
            startForeground(NOTIFICATION_ID, captureNotification(),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            if (intent.hasExtra("xToken")) {
                startXCapture(intent);
                return START_NOT_STICKY;
            }
            AntennaPodPlayback.Sample sample = playback == null ? null : playback.sample();
            main.postDelayed(connectionTimeout, FINISH_TIMEOUT_MILLIS);
            if (sample != null) startPendingCapture(sample);
            else {
                publish("Connecting to AntennaPod…", true, false);
            }
        } catch (RuntimeException failure) {
            Log.w(TAG, "Foreground service could not start", failure);
            cancelPendingStart("Capture failed. Try again.");
        }
        return START_NOT_STICKY;
    }

    private void startXCapture(Intent request) {
        XPlayback source = new XPlayback(this);
        XLive requested = new XLive(request);
        source.pin(requested.token);
        live = pageFor(source);
        if (live == null) {
            live = requested;
            if (requested.matches(source)) pages.put(source.packageName(), requested);
        }
        pendingStart = null;
        if (fileRunning || live.loading || !requested.matches(source)) {
            live.message = fileRunning ? "Finish podcast transcription first." : "Playback changed. Try again.";
            refreshMetadata();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return;
        }
        Session next = new Session(live.text);
        next.x = source;
        next.language = SpeechLanguage.valueOf(request.getStringExtra("xLanguage"));
        session = next;
        live.running = true;
        live.stopping = false;
        next.startRun(request.getBooleanExtra("fresh", false));
        try {
            next.start(request.getParcelableExtra(CONSENT_RESULT, Intent.class));
        } catch (IOException | RuntimeException error) {
            next.finish("Can’t capture audio. Check sharing.");
        }
    }

    private void startPendingCapture(AntennaPodPlayback.Sample sample) {
        if (sample.episodeId == null || !sample.local) {
            cancelPendingStart("Load an episode in AntennaPod.");
            return;
        }
        if (!sample.episodeId.equals(pendingStart.getStringExtra(EPISODE_ID))) {
            cancelPendingStart("Episode changed. Try again.");
            return;
        }
        if (fileBusy(sample.episodeId)) {
            cancelPendingStart("Finish podcast transcription first.");
            return;
        }
        loadEpisode(sample);
        if (loadFailed) {
            cancelPendingStart("Can’t load transcript. Reopen Audia.");
            return;
        }
        if (transcript == null) {
            publish("Loading saved transcript…", true, false);
            return;
        }
        Intent consent = pendingStart.getParcelableExtra(CONSENT_RESULT, Intent.class);
        if (consent == null) {
            cancelPendingStart("Playback permission is missing.");
            return;
        }
        pendingStart = null;
        main.removeCallbacks(connectionTimeout);
        if (sample.episodeId.equals(fileEpisodeId) && !fileRunning) fileMessage = null;
        Session next = new Session(transcript);
        session = next;
        try {
            next.publish("Starting playback capture…");
            next.start(consent);
        } catch (IOException | RuntimeException failure) {
            Log.w(TAG, "Playback capture could not start", failure);
            next.finish("Capture failed. Try again.");
        }
    }

    private void cancelPendingStart(String message) {
        if (pendingStart == null) return;
        pendingStart = null;
        main.removeCallbacks(connectionTimeout);
        idleStatus = message;
        publish(message, false, false);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private Notification captureNotification() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Playback transcription", NotificationManager.IMPORTANCE_LOW));
        int pendingFlags = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        Intent open = new Intent(this, TranscriptActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        Intent stop = new Intent(this, PlaybackTranscriptService.class).setAction(STOP);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(pendingStart.hasExtra("xToken") ? "Transcribing live playback" : "Transcribing AntennaPod playback")
                .setContentIntent(PendingIntent.getActivity(this, 0, open, pendingFlags))
                .addAction(new Notification.Action.Builder(
                        null, "Stop", PendingIntent.getService(this, 1, stop, pendingFlags)).build())
                .setOngoing(true)
                .build();
    }

    void requestStop() {
        if (pendingStart != null) {
            cancelPendingStart("Capture canceled.");
            return;
        }
        Session current = session;
        if (current == null || current.finishing) return;
        current.finishing = true;
        current.publish("Finishing transcript…");
        current.stopRecording();
        current.rotate();
        current.finishIfDrained();
    }

    @Override
    public void onDestroy() {
        destroyed = true;
        if (visibleService == this) visibleService = null;
        main.removeCallbacks(connectionTimeout);
        if (session != null) session.finish("");
        if (playback != null) playback.close();
        listeners.clear();
        super.onDestroy();
    }

    private static void close(ParcelFileDescriptor descriptor) {
        if (descriptor == null) return;
        try {
            descriptor.close();
        } catch (IOException ignored) {
            // The descriptor may already be closed by the audio writer.
        }
    }

    private static final class AudioChunk {
        final byte[] pcm;
        final int bytes;
        final long startNanos;
        final double position;
        final float speed;

        AudioChunk(byte[] pcm, int bytes, long startNanos, double position, float speed) {
            this.pcm = pcm;
            this.bytes = bytes;
            this.startNanos = startNanos;
            this.position = position;
            this.speed = speed;
        }

        long endNanos() {
            return startNanos + AudioAlignment.nanosForFrames(bytes / 2);
        }

        double endPosition() {
            return position + bytes * 500.0 / SAMPLE_RATE * speed;
        }

        boolean isQuiet() {
            long energy = 0;
            for (int offset = 0; offset + 1 < bytes; offset += 2) {
                int sample = (pcm[offset + 1] << 8) | (pcm[offset] & 0xff);
                energy += sample * sample;
            }
            return energy <= (long) (bytes / 2) * QUIET_RMS * QUIET_RMS;
        }
    }

    private static void saveSounds(String id, java.util.Map<Long, SoundKind> labels) {
        if ("x-live".equals(id) || labels.isEmpty()) return;
        STORAGE.execute(() -> {
            try {
                store.saveSounds(id, labels);
            } catch (RuntimeException failure) {
                Log.w(TAG, "Sound labels not saved", failure);
            }
        });
    }

    private static final ExecutorService SOUND_WORKER = new java.util.concurrent.ThreadPoolExecutor(
            1, 1, 0, java.util.concurrent.TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(4), new java.util.concurrent.ThreadPoolExecutor.DiscardOldestPolicy());

    private final class Session {
        private EpisodeTranscript episode;
        private XPlayback x;
        private EpisodeTranscript reference;
        private SpaceMatch comparison;

        void startRun(boolean fresh) {
            XLive target = live;
            target.language = language;
            target.choose = false;
            target.warning = "";
            target.revision++;
            reference = !fresh && !target.detached && target.text.hasSpeech() ? target.text : null;
            target.detached = false;
            boolean stored = LiveSpace.stored(target.mediaKey, target.duration);
            comparison = new SpaceMatch();
            String run = stored ? "space:" + java.util.UUID.randomUUID() : "x-live";
            String group = reference == null ? run : reference.episodeId;
            episode = new EpisodeTranscript(run);
            if (reference == null) target.text = episode;
            else {
                target.text = new EpisodeTranscript(group);
                target.text.include(reference);
            }
            if (stored) spaceWrite(target, () -> store.beginSpaceRun(run, group, target.duration,
                    target.mediaKey, language, LiveSpace.KEY.equals(target.mediaKey) ? LiveSpace.title(target.title) : target.title));
        }

        private void commitWords(EpisodeTranscript.FinalizedAudio finalizedAudio, List<EpisodeTranscript.Word> words,
                EpisodeTranscript.Range captured) {
            if (x != null && comparison.differs(reference, words)) {
                String run = episode.episodeId;
                reference = null;
                live.text = episode;
                live.warning = "Speech differs. Saving separately.";
                if (LiveSpace.stored(live.mediaKey, live.duration)) spaceWrite(live, () -> store.separateSpaceRun(run));
            }
            commit(finalizedAudio.append(words), captured);
        }

        private void commit(EpisodeTranscript.Change change, EpisodeTranscript.Range captured) {
            if (x != null && live.text != episode && change != null && change.coverage != null) {
                var range = change.coverage;
                live.text.merge(range.startMs, range.endMs, change.words);
            }
            saveTranscript(episode.episodeId, change, captured);
        }

        private SpeechLanguage language = SpeechLanguage.ENGLISH;
        private final LiveCaptureLimit limit = new LiveCaptureLimit();
        private final Runnable playbackCheck = this::checkPlayback;
        private long lastPosition;
        private long lastSampleNanos;
        private float lastSpeed;
        private boolean xPlaying;
        private int silentFrames;
        private final ArrayDeque<AudioChunk> pendingAudio = new ArrayDeque<>();
        private MediaProjection projection;
        private AudioRecord recorder;
        private Thread audioReader;
        private volatile boolean capturing;
        private boolean finishing;
        private RecognitionStream stream;
        private EpisodeTranscript.Draft draft;
        private AudioChunk lastCapturedChunk;
        private long captureStartMs;
        private long retryAfterNanos;
        private long recognizeAfterNanos;
        private String status;
        private final MediaProjection.Callback projectionCallback = new MediaProjection.Callback() {
            @Override public void onStop() {
                if (session == Session.this) requestStop();
            }
        };

        Session(EpisodeTranscript episode) {
            this.episode = episode;
        }

        void start(Intent consent) throws IOException {
            projection = getSystemService(MediaProjectionManager.class)
                    .getMediaProjection(Activity.RESULT_OK, consent);
            if (projection == null) throw new IOException("Capture permission denied.");
            projection.registerCallback(projectionCallback, main);
            final int uid;
            try {
                uid = getPackageManager().getApplicationInfo(x == null ? AntennaPodPlayback.PACKAGE : x.packageName(), 0).uid;
            } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
                throw new IOException("Player not installed.", missing);
            }
            AudioPlaybackCaptureConfiguration capture = new AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUid(uid)
                    .build();
            int bufferSize = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (bufferSize <= 0) throw new IOException("16 kHz mono audio is unavailable.");
            recorder = new AudioRecord.Builder()
                    .setAudioPlaybackCaptureConfig(capture)
                    .setAudioFormat(new AudioFormat.Builder()
                            .setSampleRate(SAMPLE_RATE)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .build())
                    .setBufferSizeInBytes(Math.max(bufferSize, READ_BYTES * 4))
                    .build();
            recorder.startRecording();
            if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
                throw new IOException("Can’t start capture.");
            }
            capturing = true;
            AudioRecord audio = recorder;
            audioReader = new Thread(() -> readAudio(audio), "antennapod-playback");
            audioReader.start();
            if (x != null) main.post(playbackCheck);
            publish(x == null ? "Play on this phone with Skip Silence off." : "Listening for audio…");
        }

        private void readAudio(AudioRecord audio) {
            long readFrames = 0;
            long nextFrameNanos = 0;
            AudioTimestamp timestamp = new AudioTimestamp();
            try {
                while (capturing) {
                    byte[] pcm = new byte[READ_BYTES];
                    int bytes = audio.read(pcm, 0, pcm.length, AudioRecord.READ_BLOCKING);
                    if (!capturing) break;
                    if (bytes < 0) throw new IOException("Playback read failed (" + bytes + ").");
                    if (bytes == 0) continue;
                    long firstFrame = readFrames;
                    readFrames += bytes / 2;
                    long startNanos;
                    if (x != null) {
                        long arrived = System.nanoTime() - AudioAlignment.nanosForFrames(bytes / 2);
                        startNanos = AudioAlignment.nearSample(arrived, nextFrameNanos) ? nextFrameNanos : arrived;
                        nextFrameNanos = startNanos + AudioAlignment.nanosForFrames(bytes / 2);
                    } else {
                        if (audio.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_MONOTONIC)
                                != AudioRecord.SUCCESS) continue;
                        startNanos = timestamp.nanoTime
                                + AudioAlignment.nanosForFrames(firstFrame - timestamp.framePosition);
                    }
                    main.post(() -> correlate(pcm, bytes, startNanos));
                }
            } catch (IOException | RuntimeException failure) {
                main.post(() -> {
                    if (session == this && !finishing) finish("Capture ended. Check sharing.");
                });
            } finally {
                main.post(() -> {
                    recorder = null;
                    audio.release();
                });
            }
        }

        private void correlate(byte[] pcm, int bytes, long startNanos) {
            if (!canRecognize(startNanos)) return;
            if (x != null) {
                correlateX(pcm, bytes, startNanos);
                return;
            }
            AntennaPodPlayback.Sample sample = playback.sample();
            long interval = playback.intervalStartNanos();
            if (sample == null || !sample.local || !sample.playing || !episode.episodeId.equals(sample.episodeId)
                    || startNanos < interval + AudioAlignment.TRANSITION_NANOS
                    || !AudioAlignment.nearSample(sample.clockNanos, startNanos)) {
                rotate();
                return;
            }
            double position = sample.positionAt(startNanos);
            // Hold PCM back so a late player event can invalidate audio near the transition.
            main.postDelayed(() -> {
                if (canRecognize(startNanos) && interval == playback.intervalStartNanos()) {
                    queueAudio(new AudioChunk(pcm, bytes, startNanos, position, sample.speed));
                }
            }, AudioAlignment.TRANSITION_NANOS / 1_000_000L);
        }

        // Keep checking paused players even when AudioRecord stops delivering buffers.
        private void checkPlayback() {
            if (session != this || !capturing) return;
            long now = System.nanoTime();
            x.refresh();
            if (!live.matches(x)) {
                requestStop();
                return;
            }
            boolean playing = x.playing() && x.speed() > 0 && x.position() >= 0;
            long position = x.position();
            if (limit.shouldStop(playing, position, x.duration(), android.os.SystemClock.elapsedRealtime())) {
                requestStop();
                return;
            }
            boolean changed = playing != xPlaying || (playing && XPlayback.jumped(
                    lastPosition, lastSampleNanos, lastSpeed, position, now, x.speed()));
            lastPosition = position;
            lastSampleNanos = now;
            lastSpeed = x.speed();
            if (changed) {
                xPlaying = playing;
                recognizeAfterNanos = now;
                rotate();
                publish(playing ? "Listening for audio…" : "Waiting for playback…");
            }
            main.postDelayed(playbackCheck, 250);
        }

        private void correlateX(byte[] pcm, int bytes, long startNanos) {
            long now = System.nanoTime();
            if (!xPlaying || startNanos < recognizeAfterNanos || !AudioAlignment.nearSample(now, startNanos)) return;
            double position = x.position() + (startNanos - now) / 1_000_000.0 * x.speed();
            AudioChunk chunk = new AudioChunk(pcm, bytes, startNanos, Math.max(0, position), x.speed());
            main.postDelayed(() -> {
                if (!canRecognize(startNanos) || !xPlaying) return;
                silentFrames = chunk.isQuiet() ? silentFrames + bytes / 2 : 0;
                if (silentFrames >= SAMPLE_RATE * 20) {
                    finish(x.notebook() ? "No NotebookLM audio. Check playback and sharing."
                            : x.youtube() ? "No YouTube audio. Capture may be blocked."
                            : "No X audio. Check playback and Chrome sharing.");
                    return;
                }
                queueAudio(chunk);
            }, 300);
        }

        private boolean canRecognize(long startNanos) {
            return session == this && capturing && startNanos >= recognizeAfterNanos
                    && !episode.episodeId.equals(clearingEpisodeId);
        }

        private void queueAudio(AudioChunk chunk) {
            if (pendingAudio.size() >= MAX_PENDING_CHUNKS) pendingAudio.removeFirst();
            pendingAudio.addLast(chunk);
            feedRecognizer();
        }

        private void feedRecognizer() {
            while (session == this && capturing && !pendingAudio.isEmpty()
                    && (stream == null || !stream.draining) && System.nanoTime() >= retryAfterNanos) {
                AudioChunk next = pendingAudio.removeFirst();
                if (stream == null) {
                    try {
                        stream = new RecognitionStream(new AudioAlignment(next.startNanos, next.position, next.speed));
                        publish(x == null ? "Transcribing AntennaPod…" : "Transcribing in " + language.label + "…");
                    } catch (IOException | RuntimeException failure) {
                        finish("Speech recognition failed.");
                        return;
                    }
                }

                if (!stream.alignment.append(next.startNanos, next.position, next.bytes / 2)) {
                    pendingAudio.addFirst(next);
                    stream.drain();
                    return;
                }
                recordCapturedAudio(next);
                stream.offer(next);
            }
        }

        private final byte[] soundWindow = new byte[30720];
        private int soundBytes;
        private long soundStart;

        private void labelAudio(AudioChunk chunk) {
            for (int i = 0; i < chunk.bytes;) {
                if (soundBytes == 0) soundStart = Math.round(chunk.position + i * chunk.speed / 32.0);
                int size = Math.min(chunk.bytes - i, soundWindow.length - soundBytes);
                System.arraycopy(chunk.pcm, i, soundWindow, soundBytes, size);
                soundBytes += size;
                i += size;
                if (soundBytes != soundWindow.length) continue;
                soundBytes = 0;
                byte[] pcm = soundWindow.clone();
                long center = soundStart + Math.round(480 * chunk.speed);
                var run = episode;
                SOUND_WORKER.execute(() -> {
                    var labels = SoundAnalyzer.analyze(getApplicationContext(), pcm, pcm.length, 0, 0, 960);
                    if (labels.isEmpty()) return;
                    var kind = labels.firstEntry().getValue();
                    main.post(() -> {
                        if (episode != run || run.episodeId.equals(clearingEpisodeId)) return;
                        run.sounds.put(center, kind);
                        if (x != null && live.text != run && session == this) live.text.sounds.put(center, kind);
                        saveSounds(run.episodeId, java.util.Map.of(center, kind));
                    });
                });
            }
        }

        private void recordCapturedAudio(AudioChunk chunk) {
            if (lastCapturedChunk == null
                    || !AudioAlignment.isContinuous(lastCapturedChunk.endNanos(), lastCapturedChunk.endPosition(),
                            chunk.startNanos, chunk.position)) {
                soundBytes = 0;
                captureStartMs = Math.max(0, Math.round(chunk.position));
            }
            labelAudio(chunk);
            lastCapturedChunk = chunk;
            long endMs = Math.round(chunk.endPosition());
            episode.recordCapturedAudio(captureStartMs, endMs);
            if (x != null && live.text != episode) live.text.recordCapturedAudio(captureStartMs, endMs);
            stream.captured = new EpisodeTranscript.Range(captureStartMs, endMs);
        }

        void rotate() {
            lastCapturedChunk = null;
            pendingAudio.clear();
            if (stream != null) {
                stream.acceptsDraft = false;
                stream.drain();
            }
            clearDraft();
        }

        void discardRecognition() {
            recognizeAfterNanos = System.nanoTime();
            lastCapturedChunk = null;
            pendingAudio.clear();
            draft = null;
            if (stream != null) stream.dispose();
        }

        private void clearDraft() {
            if (draft == null) return;
            draft = null;
            publish(status);
        }

        void stopRecording() {
            capturing = false;
            main.removeCallbacks(playbackCheck);
            AudioRecord audio = recorder;
            if (audio != null && audio.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
                audio.stop();
            }
            // Release capture immediately while the recognizer drains its last words.
            if (projection != null) {
                projection.unregisterCallback(projectionCallback);
                projection.stop();
                projection = null;
            }
        }

        void publish(String status) {
            this.status = status;
            if (x != null) {
                live.message = status;
                live.draft = finishing ? null : draft;
                live.stopping = finishing;
                refreshMetadata();
                return;
            }
            PlaybackTranscriptService.this.publish(status, finishing ? null : draft, true, finishing);
        }

        void finishIfDrained() {
            if (finishing && stream == null) finish("Capture stopped.");
        }

        void finish(String message) {
            if (session != this) return;
            session = null;
            if (x == null) idleStatus = message;
            else {
                live.running = false;
                live.stopping = false;
                live.draft = null;
                live.message = message;
            }
            stopRecording();
            pendingAudio.clear();
            if (stream != null) stream.dispose();
            if (audioReader == null && recorder != null) {
                recorder.release();
                recorder = null;
            }
            if (x == null) PlaybackTranscriptService.this.publish(message, false, false);
            else refreshMetadata();
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }

        private final class RecognitionStream implements RecognitionListener {
            private final AudioAlignment alignment;
            private final ArrayBlockingQueue<byte[]> audio = new ArrayBlockingQueue<>(81);
            private final byte[] end = new byte[0];
            private final EpisodeTranscript.FinalizedAudio finalizedAudio;
            private EpisodeTranscript.Range captured;
            private final Runnable timeout = () -> complete(false);
            private final Thread writer;
            private SpeechRecognizer recognizer;
            private ParcelFileDescriptor input;
            private boolean draining;
            private boolean acceptsDraft = true;
            private volatile boolean disposed;
            private volatile boolean sentEof;
            private boolean sawSegments;
            private long lastOffset = -1;
            private int quietFrames;

            RecognitionStream(AudioAlignment alignment) throws IOException {
                this.alignment = alignment;
                finalizedAudio = episode.new FinalizedAudio(alignment.position(0));
                ParcelFileDescriptor output = null;
                try {
                    ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
                    input = pipe[0];
                    output = pipe[1];
                    recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(PlaybackTranscriptService.this);
                    recognizer.setRecognitionListener(this);
                    Intent request = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.tag)
                            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                            .putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING,
                                    RecognizerIntent.FORMATTING_OPTIMIZE_LATENCY)
                            .putExtra(RecognizerIntent.EXTRA_REQUEST_WORD_TIMING, true)
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, input)
                            .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, SAMPLE_RATE)
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                            .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING,
                                    AudioFormat.ENCODING_PCM_16BIT);
                    var hints = x == null ? RecognitionQuality.hints(playback.episodeDetails().episodeTitle)
                            : RecognitionQuality.hints(x.title(), x.channel());
                    if (!hints.isEmpty()) request.putStringArrayListExtra(RecognizerIntent.EXTRA_BIASING_STRINGS, hints);
                    recognizer.startListening(request);
                    ParcelFileDescriptor sink = output;
                    writer = new Thread(() -> writeAudio(sink), "antennapod-recognition");
                    writer.start();
                } catch (IOException | RuntimeException failure) {
                    close(input);
                    close(output);
                    if (recognizer != null) recognizer.destroy();
                    throw failure;
                }
            }

            private void writeAudio(ParcelFileDescriptor output) {
                try (ParcelFileDescriptor owned = output) {
                    StructPollfd writable = new StructPollfd();
                    writable.fd = owned.getFileDescriptor();
                    writable.events = (short) OsConstants.POLLOUT;
                    Os.fcntlInt(writable.fd, OsConstants.F_SETFL, OsConstants.O_NONBLOCK);
                    StructPollfd[] descriptors = {writable};
                    while (!disposed) {
                        byte[] next = audio.take();
                        if (next == end) {
                            sentEof = true;
                            return;
                        }
                        int offset = 0;
                        while (!disposed && offset < next.length) {
                            if (Os.poll(descriptors, 100) == 0) continue;
                            try {
                                offset += Os.write(writable.fd, next, offset, next.length - offset);
                            } catch (ErrnoException failure) {
                                if (failure.errno != OsConstants.EAGAIN && failure.errno != OsConstants.EINTR) throw failure;
                            }
                        }
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                } catch (IOException | ErrnoException failure) {
                    sentEof = false;
                    main.post(() -> complete(false));
                }
            }

            void offer(AudioChunk chunk) {
                byte[] pcm = chunk.bytes == chunk.pcm.length
                        ? chunk.pcm : java.util.Arrays.copyOf(chunk.pcm, chunk.bytes);
                if (audio.remainingCapacity() <= 1 || !audio.offer(pcm)) {
                    complete(false);
                    return;
                }
                quietFrames = chunk.isQuiet() ? quietFrames + chunk.bytes / 2 : 0;
                long duration = alignment.durationMs();
                if (duration >= MAX_SESSION_MS || (duration >= MIN_SESSION_MS && quietFrames >= QUIET_FRAMES)) {
                    drain();
                }
            }

            void drain() {
                if (draining) return;
                draining = true;
                audio.offer(end);
                main.postDelayed(timeout, FINISH_TIMEOUT_MILLIS);
            }

            void dispose() {
                disposed = true;
                main.removeCallbacks(timeout);
                close(input);
                input = null;
                writer.interrupt();
                if (recognizer != null) recognizer.destroy();
                if (stream == this) stream = null;
            }

            void complete(boolean successful) {
                if (disposed || session != Session.this) return;
                boolean clean = successful && draining && sentEof;
                if (clean) {
                    commit(finalizedAudio.finish(alignment.position(alignment.durationMs())), captured);
                }
                clearDraft();
                dispose();
                if (finishing) {
                    finishIfDrained();
                } else {
                    if (clean) publish(status);
                    feedRecognizer();
                }
            }

            private String bestResult(Bundle bundle) {
                ArrayList<String> results = bundle.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                return results == null || results.isEmpty() ? "" : results.get(0).trim();
            }

            private void finalized(Bundle results) {
                if (disposed || session != Session.this || stream != this) return;
                draft = null;
                mergeFinalizedWords(results);
                publish(status);
            }

            private void mergeFinalizedWords(Bundle results) {
                ArrayList<RecognitionPart> resultParts = results.getParcelableArrayList(
                        SpeechRecognizer.RECOGNITION_PARTS, RecognitionPart.class);
                if (resultParts == null || resultParts.isEmpty()) {
                    if (!bestResult(results).isEmpty()) {
                        finalizedAudio.markUncertain();
                        Log.i(TAG, "Finalized speech arrived without word offsets.");
                    }
                    return;
                }

                long[] times = new long[resultParts.size()];
                String[] texts = new String[times.length];
                for (int i = 0; i < times.length; i++) {
                    var part = resultParts.get(i);
                    times[i] = part.getTimestampMillis();
                    String text = part.getFormattedText();
                    texts[i] = text == null || text.isBlank() ? part.getRawText() : text;
                }
                mergeTimedWords(times, texts);
            }

            private void mergeTimedWords(long[] times, String[] texts) {
                ArrayList<EpisodeTranscript.Word> words = new ArrayList<>(times.length);
                boolean[] keep = RecognitionQuality.validOffsets(times, lastOffset, alignment.durationMs());
                for (int i = 0; i < times.length; i++) {
                    if (!keep[i]) {
                        if (!words.isEmpty()) {
                            commitWords(finalizedAudio, words, captured);
                            words = new ArrayList<>();
                        }
                        finalizedAudio.markUncertain();
                        continue;
                    }
                    String text = texts[i];
                    if (text.isBlank()) continue;
                    lastOffset = times[i];
                    words.add(new EpisodeTranscript.Word(alignment.position(lastOffset), text.strip()));
                }
                if (!words.isEmpty()) commitWords(finalizedAudio, words, captured);
            }

            @Override public void onReadyForSpeech(Bundle params) {
                close(input);
                input = null;
            }

            @Override public void onPartialResults(Bundle results) {
                showPartial(bestResult(results));
            }

            private void showPartial(String text) {
                if (disposed || !acceptsDraft || finishing || session != Session.this || stream != this) return;
                long startMs = lastOffset < 0 ? alignment.position(0) : alignment.position(lastOffset) + 1;
                EpisodeTranscript shown = x == null ? episode : live.text;
                if (text.isEmpty() || !shown.isUncovered(startMs, alignment.position(alignment.durationMs()))) {
                    clearDraft();
                    return;
                }
                if (draft != null && draft.positionMs == startMs && draft.section.text.equals(text)) return;
                if (draft == null) Log.d(TAG, "Showing live transcript before finalization.");
                draft = new EpisodeTranscript.Draft(text, startMs);
                publish(status);
            }

            @Override public void onSegmentResults(Bundle results) {
                sawSegments = true;
                finalized(results);
            }

            @Override public void onResults(Bundle results) {
                if (!sawSegments) finalized(results);
                complete(true);
            }

            @Override public void onEndOfSegmentedSession() {
                complete(true);
            }

            @Override public void onError(int code) {
                if (disposed || session != Session.this) return;
                Log.w(TAG, "On-device recognition error " + code);
                if (code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                        || code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED) {
                    finish("Enable the " + language.label + " speech model.");
                    return;
                }
                if (code != SpeechRecognizer.ERROR_NO_MATCH && code != SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    retryAfterNanos = System.nanoTime() + 500_000_000L;
                }
                complete(false);
            }

            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rms) {}
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onEvent(int eventType, Bundle params) {}
        }
    }
}
