package local.scribe.livetranscript;

import java.util.ArrayList;
import java.util.List;

// A recorded Space is identified by its title and duration. A live Space only has a title.
final class LiveSpace {
    static final String KEY = "space";

    static boolean stored(String mediaKey, long durationMs) {
        return durationMs > 0 || KEY.equals(mediaKey);
    }

    // Live positions and recording positions do not share a timeline.
    static boolean detached(long savedDurationMs, long playingDurationMs) {
        return savedDurationMs <= 0 || playingDurationMs <= 0;
    }

    // Null when the page title says nothing about which Space is playing.
    static String title(String raw) {
        String name = SpaceTitle.clean(raw == null ? null : raw.replaceFirst("^\\s*\\(\\d+\\+?\\)\\s*", ""));
        return name == null || name.matches("(?i)Spaces?|X audio") ? null : name;
    }

    // X changes the page title while the user browses, so an uninformative title is not a mismatch.
    static boolean sameSpace(String page, String playing, boolean hasTranscript) {
        String before = title(page), now = title(playing);
        if (now == null) return true;
        return before == null ? hasTranscript : before.equalsIgnoreCase(now);
    }

    static final class Match {
        final List<TranscriptStore.SpaceChoice> choices;
        // False when the user has to confirm that a transcript belongs to this recording.
        final boolean certain;

        Match(List<TranscriptStore.SpaceChoice> choices, boolean certain) {
            this.choices = choices;
            this.certain = certain;
        }
    }

    // The candidates already share the recording's duration.
    static Match recording(String playing, List<TranscriptStore.SpaceChoice> sameDuration) {
        var likely = offers(playing, sameDuration);
        return likely.isEmpty() ? new Match(sameDuration, false) : new Match(likely, true);
    }

    // Prefer the same title. Otherwise leave out transcripts known to be from another Space.
    static List<TranscriptStore.SpaceChoice> offers(String playing, List<TranscriptStore.SpaceChoice> saved) {
        String wanted = title(playing);
        List<TranscriptStore.SpaceChoice> same = new ArrayList<>();
        List<TranscriptStore.SpaceChoice> possible = new ArrayList<>();
        for (var choice : saved) {
            String name = title(choice.title);
            if (wanted != null && wanted.equalsIgnoreCase(name)) same.add(choice);
            else if (wanted == null || name == null) possible.add(choice);
        }
        return same.isEmpty() ? possible : same;
    }
}
