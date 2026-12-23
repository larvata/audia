package local.scribe.livetranscript;

import android.app.Notification;
import android.media.session.MediaSession;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import java.util.HashMap;
import java.util.Map;

// Listener callbacks and playback scans run on the main thread.
public final class MediaAccess extends NotificationListenerService {
    private static final Map<String, MediaSession.Token> spaces = new HashMap<>();

    static boolean isSpace(MediaSession.Token token) {
        return token != null && spaces.containsValue(token);
    }

    @Override public void onListenerConnected() {
        spaces.clear();
        StatusBarNotification[] active = getActiveNotifications();
        if (active != null) for (var item : active) onNotificationPosted(item);
    }

    @Override public void onListenerDisconnected() {
        spaces.clear();
    }

    @Override public void onNotificationRemoved(StatusBarNotification item) {
        spaces.remove(item.getKey());
    }

    @Override public void onNotificationPosted(StatusBarNotification item) {
        if (!SourcePager.CHROME.equals(item.getPackageName())) return;
        spaces.remove(item.getKey());
        Notification n = item.getNotification();
        if (!Notification.CATEGORY_TRANSPORT.equals(n.category) || n.extras == null) return;
        MediaSession.Token token = n.extras.getParcelable(Notification.EXTRA_MEDIA_SESSION, MediaSession.Token.class);
        if (token != null && XPlayback.isXSite(n.extras.getCharSequence(Notification.EXTRA_SUB_TEXT))) {
            spaces.put(item.getKey(), token);
        }
    }
}
