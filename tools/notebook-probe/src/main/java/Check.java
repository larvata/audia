package local.scribe.notebookread;

import android.app.Instrumentation;
import android.content.ComponentName;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Read only the current ID digest and duration through the published Android browser. */
public final class Check extends Instrumentation {
    private MediaBrowser browser;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private void done(String message) {
        handler.removeCallbacksAndMessages(null);
        browser.disconnect();
        Bundle out = new Bundle();
        out.putString("stream", message);
        finish(0, out);
    }

    @Override public void onCreate(Bundle args) {
        ComponentName service = new ComponentName("com.google.android.apps.labs.language.tailwind",
                "com.ryanheise.audioservice.AudioService");
        browser = new MediaBrowser(getTargetContext(), service, new MediaBrowser.ConnectionCallback() {
            @Override public void onConnectionFailed() { done("connection failed"); }

            @Override public void onConnected() {
                try {
                    MediaController player = new MediaController(getTargetContext(), browser.getSessionToken());
                    MediaMetadata metadata = player.getMetadata();
                    String id = metadata == null ? null : metadata.getDescription().getMediaId();
                    if (id == null) {
                        done("no media ID");
                        return;
                    }
                    byte[] bytes = MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
                    StringBuilder hash = new StringBuilder();
                    for (byte value : bytes) hash.append(String.format("%02x", value));
                    done("idHash=" + hash + " duration=" + metadata.getLong(MediaMetadata.METADATA_KEY_DURATION));
                } catch (Exception failure) {
                    done(failure.getClass().getSimpleName());
                }
            }
        }, null);
        handler.postDelayed(() -> done("timeout"), 15000);
        browser.connect();
    }
}
