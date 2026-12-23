package local.scribe.livetranscript;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.SystemClock;

import java.util.List;
import java.util.Locale;

final class XPlayback {
    private final Context context;
    private final ComponentName access;
    private final MediaSessionManager sessions;
    private static final String NOTEBOOK = SourcePager.NOTEBOOK;
    private static final String YOUTUBE = SourcePager.YOUTUBE;
    private MediaController controller;
    private String channel = "";
    private android.graphics.Bitmap artwork;
    private String mediaKey = "space";

    boolean notebook() { return controller != null && NOTEBOOK.equals(controller.getPackageName()); }
    String preferenceName() { return notebook() ? "notebooklm" : youtube() ? "youtube" : "space"; }
    String itemName() { return notebook() ? "Audio Overview" : youtube() ? "video" : "Space"; }
    boolean youtube() { return controller != null && YOUTUBE.equals(controller.getPackageName()); }
    android.app.PendingIntent sessionActivity() {
        return controller == null ? null : controller.getSessionActivity();
    }
    String packageName() { return controller.getPackageName(); }
    String channel() { return channel; }
    android.graphics.Bitmap artwork() { return artwork; }
    String mediaKey() { return mediaKey; }
    String videoUrl() {
        if (!youtube()) return null;
        MediaMetadata meta = controller.getMetadata();
        return meta == null ? null : SourceLink.videoUrl(meta.getString(MediaMetadata.METADATA_KEY_MEDIA_URI),
                meta.getString(MediaMetadata.METADATA_KEY_MEDIA_ID));
    }

    static String notebookIdentity(String id, String title) {
        return id == null || id.isBlank() ? "notebooklm:title:" + title : "notebooklm:id:" + id;
    }

    static String identity(boolean youtube, String title, String channel) {
        // Duration is matched separately. X page titles change during navigation.
        return youtube ? "youtube:" + channel.length() + ":" + channel + title : "space";
    }

    Intent captureRequest() {
        return new Intent(context, PlaybackTranscriptService.class)
                .putExtra("xToken", token()).putExtra("xTitle", title)
                .putExtra("xDuration", duration).putExtra("mediaKey", mediaKey);
    }
    private PlaybackState state;
    private String title;
    private long duration;
    private long nextCheck;
    final SourcePager pager = new SourcePager();
    private final java.util.Map<String, Entry> players = new java.util.HashMap<>();
    private String playingPackage;
    private android.media.session.MediaSession.Token pinned;

    private static final class Entry {
        final MediaController player;
        final PlaybackState playback;
        final MediaMetadata metadata;

        Entry(MediaController player, PlaybackState playback, MediaMetadata metadata) {
            this.player = player;
            this.playback = playback;
            this.metadata = metadata;
        }
    }

    XPlayback(Context context) {
        this.context = context;
        access = new ComponentName(context, MediaAccess.class);
        sessions = context.getSystemService(MediaSessionManager.class);
    }

    boolean allowed() {
        return context.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(access);
    }

    private static final List<String> X_SITES = List.of("x.com", "twitter.com", "www.x.com", "www.twitter.com");

    static boolean isXSite(CharSequence site) {
        return site != null && X_SITES.contains(site.toString().strip().toLowerCase(Locale.ROOT));
    }

    static boolean isX(String artist, String title) {
        String site = artist == null ? "" : artist.toLowerCase(Locale.ROOT).strip();
        if (X_SITES.contains(site)) return true;
        // Chrome can supply the Space host instead of the site in the artist field.
        if (title == null || !title.stripTrailing().endsWith(" / X")) return false;
        return !site.contains("://") && !site.matches("[a-z0-9.-]+\\.[a-z]{2,}(:[0-9]+)?/?");
    }

    void reset() {
        players.clear();
        playingPackage = null;
        controller = null;
        state = null;
        nextCheck = 0;
    }

    boolean available() {
        return state != null && (playing() || state.getState() == PlaybackState.STATE_PAUSED
                || state.getState() == PlaybackState.STATE_BUFFERING);
    }

    boolean select(boolean podcast, boolean podcastPlaying, boolean keepSpace) {
        long now = SystemClock.elapsedRealtime();
        if (now >= nextCheck) {
            nextCheck = now + 1000;
            scan();
        }
        var others = new java.util.HashSet<>(players.keySet());
        if (keepSpace) others.add(SourcePager.CHROME);
        pager.update(podcast, podcastPlaying, others, playingPackage);
        use(players.get(pager.current()));
        return available();
    }

    void pin(android.media.session.MediaSession.Token token) {
        pinned = token;
        refresh();
    }

    android.media.session.MediaSession.Token token() {
        return controller == null ? null : controller.getSessionToken();
    }

    // Android may rebase the playback timestamp on each query during continuous play.
    static boolean jumped(long previous, long before, float speed, long current, long now, float currentSpeed) {
        double expected = previous + (now - before) * speed / 1_000_000.0;
        return speed != currentSpeed || Math.abs(expected - current) > 200;
    }

    float speed() { return state.getPlaybackSpeed(); }

    void refresh() {
        scan();
        if (pinned == null) {
            use(players.get(pager.current()));
        } else {
            Entry match = null;
            for (Entry entry : players.values()) {
                if (pinned.equals(entry.player.getSessionToken())) match = entry;
            }
            use(match);
        }
    }

    private void scan() {
        players.clear();
        playingPackage = null;
        if (!allowed()) return;
        try {
            for (MediaController player : sessions.getActiveSessions(access)) {
                String name = player.getPackageName();
                if (SourcePager.PODCAST.equals(name) || !SourcePager.ORDER.contains(name)) continue;
                if (pinned != null && !pinned.equals(player.getSessionToken())) continue;
                MediaMetadata meta = player.getMetadata();
                if (meta == null) continue;
                String page = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
                String artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST);
                if (SourcePager.CHROME.equals(name) ? !isX(artist, page)
                        && !MediaAccess.isSpace(player.getSessionToken()) : page == null || page.isBlank()) continue;
                PlaybackState playback = player.getPlaybackState();
                if (playback == null) continue;
                int mode = playback.getState();
                boolean playing = mode == PlaybackState.STATE_PLAYING;
                if (!playing && mode != PlaybackState.STATE_PAUSED && mode != PlaybackState.STATE_BUFFERING) continue;
                Entry prior = players.get(name);
                if (prior != null && (!playing || prior.playback.getState() == PlaybackState.STATE_PLAYING)) continue;
                players.put(name, new Entry(player, playback, meta));
                if (playing && playingPackage == null) playingPackage = name;
            }
        } catch (SecurityException revoked) {
            reset();
        }
    }

    private void use(Entry entry) {
        if (entry == null) {
            controller = null;
            state = null;
            return;
        }
        if (controller == entry.player && state == entry.playback) return;
        controller = entry.player;
        state = entry.playback;
        MediaMetadata meta = entry.metadata;
        String page = meta.getString(MediaMetadata.METADATA_KEY_TITLE);
        String artist = meta.getString(MediaMetadata.METADATA_KEY_ARTIST);
        title = page == null || page.isBlank() ? "X audio" : page;
        channel = artist != null && (youtube() || (!notebook()
                && !X_SITES.contains(artist.strip().toLowerCase(Locale.ROOT)))) ? artist.strip() : "";
        mediaKey = notebook() ? notebookIdentity(meta.getString(MediaMetadata.METADATA_KEY_MEDIA_ID), title)
                : identity(youtube(), title, channel);
        artwork = youtube() ? meta.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) : null;
        duration = meta.getLong(MediaMetadata.METADATA_KEY_DURATION);
    }

    String title() { return title; }
    long duration() { return duration; }
    boolean playing() { return state.getState() == PlaybackState.STATE_PLAYING; }

    static long estimate(long position, long updated, float speed, boolean playing, long now) {
        if (position < 0) return -1;
        if (!playing || updated <= 0 || now <= updated) return position;
        return Math.max(0, position + Math.round((now - updated) * (double) speed));
    }

    long position() {
        return estimate(state.getPosition(), state.getLastPositionUpdateTime(), state.getPlaybackSpeed(),
                playing(), SystemClock.elapsedRealtime());
    }

    boolean canSeek() {
        return available() && (state.getActions() & PlaybackState.ACTION_SEEK_TO) != 0;
    }

    boolean replay(PlaybackTranscriptService.XLive expected, long positionMs) {
        refresh();
        if (expected == null || !expected.matches(this) || !canSeek() || positionMs < 0) return false;
        var controls = controller.getTransportControls();
        controls.seekTo(duration > 0 ? Math.min(positionMs, duration) : positionMs);
        if (state.getState() == PlaybackState.STATE_PAUSED && canToggle()) controls.play();
        nextCheck = 0;
        return true;
    }

    boolean canToggle() {
        long action = playing() ? PlaybackState.ACTION_PAUSE : PlaybackState.ACTION_PLAY;
        return (state.getActions() & (action | PlaybackState.ACTION_PLAY_PAUSE)) != 0;
    }

    void toggle() {
        refresh();
        if (controller == null || !canToggle()) return;
        if (playing()) controller.getTransportControls().pause();
        else controller.getTransportControls().play();
        nextCheck = 0;
    }
}
