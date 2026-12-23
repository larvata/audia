package local.scribe.livetranscript;

import android.text.Html;

import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;

final class SpaceTitle {
    static final Executor WORKER = Executors.newSingleThreadExecutor();
    private static final Pattern TITLE = Pattern.compile("(?is)<title[^>]*>([^<]{1,2048})</title>");

    static String clean(CharSequence value) {
        if (value == null || value.length() > 2048) return null;
        String name = value.toString().replaceAll("[\\s\\p{Cf}]+", " ").strip()
                .replaceFirst("(?i)^(?:Play recording|Listen live|Join Space):\\s*", "")
                .replaceFirst("(?i)\\s+[/|]\\s+(X|Twitter)$", "").strip();
        if (name.isEmpty() || name.length() > 180 || name.contains("://")
                || name.matches("(?i)X|Twitter|X Space[s]?|History|Home|Log in.*|Sign up.*|Join now|Listen now|Share")) return null;
        return name;
    }

    static String caption(CharSequence text) {
        if (text == null || text.length() > 65536) return null;
        return clean(text.toString().replaceAll("(?i)https?://\\S+", "").strip());
    }

    static String pageTitle(String html) {
        var match = TITLE.matcher(html);
        return match.find() ? match.group(1) : null;
    }

    // Fetch only the public preview of a validated Space, never a supplied URL.
    static String lookup(String id) {
        if (!id.matches("[a-zA-Z0-9]{8,32}")) return null;
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(SpaceLink.url(id) + "/peek").openConnection();
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(4000);
            connection.setReadTimeout(4000);
            if (connection.getResponseCode() != 200) return null;
            try (var reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                StringBuilder head = new StringBuilder();
                char[] buffer = new char[2048];
                while (head.length() < 32768) {
                    int count = reader.read(buffer);
                    if (count < 0) break;
                    head.append(buffer, 0, count);
                    String title = pageTitle(head.toString());
                    if (title != null) return clean(Html.fromHtml(title, Html.FROM_HTML_MODE_COMPACT));
                    if (head.indexOf("</head>") >= 0) break;
                }
            }
        } catch (IOException | RuntimeException unavailable) {
            // A private or offline Space can still be linked by duration.
        } finally {
            if (connection != null) connection.disconnect();
        }
        return null;
    }
}
