package local.scribe.livetranscript;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.net.Uri;
import android.util.Log;

import androidx.media3.common.DeviceInfo;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;

import com.google.common.util.concurrent.ListenableFuture;

import java.util.StringJoiner;
import java.util.concurrent.ExecutionException;

final class AntennaPodPlayback implements Player.Listener, AutoCloseable {
    static final String PACKAGE = "de.danoeh.antennapod";
    private static final String SERVICE = PACKAGE + ".playback.service.Media3PlaybackService";
    private static final String TAG = "AntennaPodPractice";

    static boolean hasEpisodeId(String id) {
        // AntennaPod uses zero for items without a local FeedMedia record.
        if (id == null || id.isEmpty()) return false;
        try {
            return Long.parseLong(id) > 0;
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    static final class Sample {
        final String episodeId;
        final long clockNanos;
        final long positionMs;
        final long durationMs;
        final float speed;
        final boolean playing;
        final boolean local;
        final boolean playWhenReady;
        final Player.Commands commands;

        Sample(MediaController player) {
            long before = System.nanoTime();
            positionMs = player.getCurrentPosition();
            clockNanos = before + (System.nanoTime() - before) / 2;
            durationMs = player.getDuration();
            speed = player.getPlaybackParameters().speed;
            playing = player.isPlaying();
            local = player.getDeviceInfo().playbackType == DeviceInfo.PLAYBACK_TYPE_LOCAL;
            playWhenReady = player.getPlayWhenReady();
            commands = player.getAvailableCommands();
            MediaItem item = commands.contains(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
                    ? player.getCurrentMediaItem() : null;
            episodeId = item == null || item.mediaId.isEmpty() ? null : item.mediaId;
        }

        double positionAt(long nanos) {
            return positionMs + (nanos - clockNanos) / 1_000_000.0 * speed;
        }

        String describe() {
            StringJoiner commandIds = new StringJoiner(", ", "[", "]");
            for (int index = 0; index < commands.size(); index++) {
                commandIds.add(Integer.toString(commands.get(index)));
            }
            return "episode=" + episodeId + " positionMs=" + positionMs + " speed=" + speed
                    + " playing=" + playing + " local=" + local
                    + " seekToPosition=" + commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                    + " playPause=" + commands.contains(Player.COMMAND_PLAY_PAUSE)
                    + " commands=" + commandIds;
        }
    }

    static final class EpisodeDetails {
        static final EpisodeDetails EMPTY = new EpisodeDetails("", "", null, null);
        final String podcastName;
        final String episodeTitle;
        final byte[] artworkData;
        final Uri artworkUri;

        EpisodeDetails(String podcastName, String episodeTitle, byte[] artworkData, Uri artworkUri) {
            this.podcastName = podcastName;
            this.episodeTitle = episodeTitle;
            this.artworkData = artworkData;
            this.artworkUri = artworkUri;
        }
    }

    private final Runnable changed;
    private final Runnable metadataChanged;
    private final ListenableFuture<MediaController> future;
    private MediaController controller;
    private String connectionStatus = "Connecting to AntennaPod…";
    private boolean closed;
    private long intervalStartNanos = System.nanoTime();

    AntennaPodPlayback(Context context, Runnable changed, Runnable metadataChanged) {
        this.changed = changed;
        this.metadataChanged = metadataChanged;
        SessionToken token = new SessionToken(context, new ComponentName(PACKAGE, SERVICE));
        future = new MediaController.Builder(context, token)
                .setListener(new MediaController.Listener() {
                    @Override public void onDisconnected(MediaController player) {
                        if (closed || player != controller) return;
                        controller = null;
                        connectionStatus = "AntennaPod disconnected. Reopen Audia.";
                        invalidate();
                    }
                })
                .buildAsync();
        future.addListener(() -> {
            if (closed) return;
            try {
                controller = future.get();
                controller.addListener(this);
                connectionStatus = "Load an episode in AntennaPod.";
                Log.i(TAG, "Controller connected. " + sample().describe());
            } catch (ExecutionException failure) {
                connectionStatus = "AntennaPod declined the playback connection.";
                Log.w(TAG, connectionStatus, failure.getCause());
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                connectionStatus = "AntennaPod disconnected.";
            }
            invalidate();
        }, context.getMainExecutor());
    }

    android.app.PendingIntent sessionActivity() {
        return controller == null ? null : controller.getSessionActivity();
    }

    Sample sample() {
        return controller == null ? null : new Sample(controller);
    }

    String episodeAudioUrl(String episodeId) {
        if (episodeId == null || controller == null
                || !controller.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)) return null;
        MediaItem item = controller.getCurrentMediaItem();
        if (item == null || !episodeId.equals(item.mediaId)) return null;
        Bundle extras = item.mediaMetadata.extras;
        String url = extras == null ? null : extras.getString("stream_url");
        return url == null || url.isBlank() ? null : url;
    }

    EpisodeDetails episodeDetails() {
        if (controller == null || !controller.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)) {
            return EpisodeDetails.EMPTY;
        }
        MediaItem item = controller.getCurrentMediaItem();
        if (item == null || item.mediaId.isEmpty()) return EpisodeDetails.EMPTY;

        MediaMetadata episode = item.mediaMetadata;
        MediaMetadata current = controller.isCommandAvailable(Player.COMMAND_GET_METADATA)
                ? controller.getMediaMetadata() : MediaMetadata.EMPTY;
        String podcastName = firstText(episode.subtitle, episode.artist, current.subtitle, current.artist);
        String episodeTitle = firstText(episode.title, episode.displayTitle, current.title, current.displayTitle);
        byte[] artwork = episode.artworkData != null ? episode.artworkData : current.artworkData;
        Uri artworkUri = episode.artworkUri != null ? episode.artworkUri : current.artworkUri;
        return new EpisodeDetails(podcastName, episodeTitle, artwork, artworkUri);
    }

    private static String firstText(CharSequence... values) {
        for (CharSequence value : values) {
            if (value != null) {
                String text = value.toString().strip();
                if (!text.isEmpty()) return text;
            }
        }
        return "";
    }

    String status() {
        return connectionStatus;
    }

    long intervalStartNanos() {
        return intervalStartNanos;
    }

    @Override public void onEvents(Player player, Player.Events events) {
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_AVAILABLE_COMMANDS_CHANGED, Player.EVENT_DEVICE_INFO_CHANGED)) {
            invalidate();
        } else if (events.contains(Player.EVENT_MEDIA_METADATA_CHANGED)) {
            metadataChanged.run();
        }
    }

    boolean replay(String episodeId, long positionMs, boolean recoveringGap) {
        Sample before = sample();
        if (episodeId == null || before == null || !before.local || !episodeId.equals(before.episodeId)
                || !before.commands.contains(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                || (!before.playWhenReady && !before.commands.contains(Player.COMMAND_PLAY_PAUSE))) {
            return false;
        }
        positionMs = recoveringGap ? AudioAlignment.gapRecoveryPosition(positionMs, before.speed)
                : Math.max(0, positionMs);
        invalidate();
        Log.i(TAG, "Seek/play requested. targetMs=" + positionMs + " " + before.describe());
        controller.seekTo(positionMs);
        Sample after = sample();
        if (after == null || !episodeId.equals(after.episodeId)) return false;
        if (!after.playWhenReady) {
            if (!after.commands.contains(Player.COMMAND_PLAY_PAUSE)) return false;
            controller.play();
        }
        return true;
    }

    void togglePlayback() {
        Sample before = sample();
        if (before == null || before.episodeId == null
                || !before.commands.contains(Player.COMMAND_PLAY_PAUSE)) return;
        if (before.playWhenReady) controller.pause();
        else controller.play();
    }

    private void invalidate() {
        intervalStartNanos = System.nanoTime();
        changed.run();
    }

    @Override public void close() {
        closed = true;
        if (controller != null) controller.removeListener(this);
        MediaController.releaseFuture(future);
        controller = null;
    }
}
