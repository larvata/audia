package local.scribe.livetranscript;

import java.net.URI;
import java.util.regex.Pattern;

// Only retain the source URL. Tracking, playlist and playback parameters
// belong to the share, not to the transcript's identity.
final class SourceLink {
    private static final Pattern URL = Pattern.compile("(?i)(?:^|[\\s(<「【])(https?://[^\\s<>「」【】)]+)");
    private static final Pattern VIDEO = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final String UUID = "[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}";
    private static final Pattern NOTEBOOK = Pattern.compile("/(?:u/[0-9]+/)?notebook/(" + UUID + ")/?");
    private final String source;
    private final String url;

    private SourceLink(String source, String url) {
        this.source = source;
        this.url = url;
    }

    String url() { return url; }
    String source() { return source; }
    boolean youtube() { return SourcePager.YOUTUBE.equals(source); }
    boolean notebook() { return SourcePager.NOTEBOOK.equals(source); }
    boolean space() { return SourcePager.CHROME.equals(source); }

    static String preference(String source) {
        if (SourcePager.YOUTUBE.equals(source)) return "waitingYouTube";
        if (SourcePager.NOTEBOOK.equals(source)) return "waitingNotebook";
        if (SourcePager.CHROME.equals(source)) return "waitingSpace";
        return null;
    }

    boolean matchesKey(String key) {
        if (key == null) return false;
        if (notebook()) return key.startsWith("notebooklm:id:") || key.startsWith("notebooklm:title:");
        return youtube() ? key.startsWith("youtube:") : key.equals("space");
    }

    String label() {
        if (space()) return "X Space";
        if (youtube()) return "YouTube video";
        return url.contains("?artifactId=") ? "NotebookLM Audio Overview" : "NotebookLM notebook";
    }

    static SourceLink parse(CharSequence text) {
        if (text == null || text.length() > 65536) return null;
        String space = SpaceLink.id(text);
        SourceLink result = space == null ? null : new SourceLink(SourcePager.CHROME, SpaceLink.url(space));
        var urls = URL.matcher(text);
        while (urls.find()) {
            String raw = urls.group(1).replaceFirst("[.,。!]+$", "");
            String video = videoUrl(raw, null);
            SourceLink next = video == null ? notebookLink(raw) : new SourceLink(SourcePager.YOUTUBE, video);
            if (next == null) continue;
            if (result != null && !result.url.equals(next.url)) return null;
            result = next;
        }
        return result;
    }

    // A notebook and its Android playback item have separate IDs. Preserve the
    // artifact selector when present, without contacting Google or changing access.
    private static SourceLink notebookLink(String raw) {
        URI uri;
        try { uri = URI.create(raw); }
        catch (IllegalArgumentException invalid) { return null; }
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getPort() != -1) return null;
        String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
        if (host.equals("notebooklm.link.google") && uri.getRawPath().matches("/[a-zA-Z0-9_-]{4,128}")) {
            return new SourceLink(SourcePager.NOTEBOOK, "https://" + host + uri.getRawPath());
        }
        if (!host.equals("notebooklm.google.com") && !host.equals("notebook.google.com")
                && !host.equals("notebooklm.google")) return null;
        var notebook = NOTEBOOK.matcher(uri.getRawPath());
        if (!notebook.matches()) return null;
        String artifact = null;
        if (uri.getRawQuery() != null) {
            for (String param : uri.getRawQuery().split("&")) {
                if (!param.startsWith("artifactId=")) continue;
                String value = param.substring("artifactId=".length());
                if (artifact != null || !value.matches(UUID)) return null;
                artifact = value;
            }
        }
        return new SourceLink(SourcePager.NOTEBOOK, "https://" + host + "/notebook/" + notebook.group(1)
                + (artifact == null ? "" : "?artifactId=" + artifact));
    }

    static String videoUrl(String uri, String mediaId) {
        String id = videoId(uri);
        if (id == null && mediaId != null) {
            id = VIDEO.matcher(mediaId).matches() ? mediaId : videoId(mediaId);
        }
        return id == null ? null : "https://www.youtube.com/watch?v=" + id;
    }

    private static String videoId(String raw) {
        if (raw == null) return null;
        URI uri;
        try { uri = URI.create(raw); }
        catch (IllegalArgumentException invalid) { return null; }
        if (!("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getPort() != -1) return null;
        String host = uri.getHost().toLowerCase(java.util.Locale.ROOT);
        String path = uri.getRawPath();
        String id = null;
        if (host.equals("youtu.be") || host.equals("www.youtu.be")) {
            if (path.startsWith("/")) id = path.substring(1);
        } else if (host.equals("youtube.com") || host.equals("www.youtube.com") || host.equals("m.youtube.com")) {
            if (path.equals("/watch") && uri.getRawQuery() != null) {
                for (String param : uri.getRawQuery().split("&")) {
                    if (!param.startsWith("v=")) continue;
                    if (id != null) return null;
                    id = param.substring(2);
                }
            } else if (path.startsWith("/shorts/") || path.startsWith("/live/") || path.startsWith("/embed/")) {
                id = path.substring(path.indexOf('/', 1) + 1);
            }
        }
        return id != null && VIDEO.matcher(id).matches() ? id : null;
    }
}
