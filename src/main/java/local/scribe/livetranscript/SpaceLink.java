package local.scribe.livetranscript;

import java.util.regex.Pattern;

final class SpaceLink {
    private static final Pattern LINK = Pattern.compile(
            "(?i)(?:^|[\\s(<「【])https?://(?:(?:www|mobile)\\.)?(?:x|twitter)\\.com/i/spaces/"
            + "([a-z0-9]{8,32})(?=/?(?:[?#\\s)>」】,。!]|$))");

    static String id(CharSequence text) {
        if (text == null || text.length() > 65536) return null;
        var links = LINK.matcher(text);
        String id = null;
        while (links.find()) {
            if (id != null && !id.equals(links.group(1))) return null;
            id = links.group(1);
        }
        return id;
    }

    static String url(String id) { return "https://x.com/i/spaces/" + id; }
}
