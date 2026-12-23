package local.scribe.livetranscript;

import java.util.Locale;

final class TranscriptExport {
    static String filename(String podcast, String episode) {
        String show = clean(podcast, 40);
        String title = clean(episode, 100);
        String name = show.isEmpty() || show.equalsIgnoreCase(title) ? title
                : title.isEmpty() ? show : show + " - " + title;
        return (name.isEmpty() ? "Podcast transcript" : name) + ".txt";
    }

    private static String clean(String value, int limit) {
        String safe = value.replaceAll("[\\\\/:*?\"<>|\\p{Cc}]+", " ")
                .replaceAll("\\s+", " ").strip().replaceAll("^\\.+|\\.+$", "").strip();
        int length = Math.min(limit, safe.codePointCount(0, safe.length()));
        return safe.substring(0, safe.offsetByCodePoints(0, length)).strip();
    }

    static String format(String podcast, String episode, long duration, EpisodeTranscript.Display display) {
        return format(podcast, episode, duration, display, false);
    }

    static String format(String source, String title, long duration, EpisodeTranscript.Display display, boolean external) {
        StringBuilder out = new StringBuilder();
        out.append(external ? "Use this transcript as context for our conversation. "
                : "Use this podcast transcript as context for our conversation. ")
                .append(external ? "When answering questions, include relevant timestamps "
                        : "When answering questions about the episode, include relevant timestamps ")
                .append("so I can replay those sections. The transcript was automatically generated ")
                .append("and may contain recognition errors or missing passages.\n\n");
        if (!source.isBlank()) out.append(external ? "Source: " : "Podcast: ").append(source).append('\n');
        if (!title.isBlank()) out.append(external ? "Title: " : "Episode: ").append(title).append('\n');
        if (duration > 0) out.append("Duration: ").append(time(duration)).append('\n');
        out.append("\nAutomatically transcribed by Audia. Timestamps indicate sentence starts.\n\n");
        for (var section : display.sections) {
            var gap = section.gap;
            if (gap != null) {
                if (section.unfinished || gap.endMs - gap.startMs >= 1000) {
                    out.append('[').append(time(gap.startMs)).append(" – ").append(time(gap.endMs))
                            .append(section.unfinished ? " not yet transcribed]\n" : " untranscribed]\n");
                }
            } else {
                out.append('[').append(time(section.replayPositionMs)).append("] ")
                        .append(section.text).append('\n');
            }
        }
        return out.toString();
    }

    private static String time(long ms) {
        long seconds = Math.max(0, ms) / 1000;
        return String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
    }
}
