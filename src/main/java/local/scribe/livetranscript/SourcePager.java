package local.scribe.livetranscript;

import java.util.ArrayList;
import java.util.List;

// Keep the order independent of Android's most-recently-active session ordering.
final class SourcePager {
    static final boolean ANIMATE_SWITCH = false;
    static final String PODCAST = AntennaPodPlayback.PACKAGE;
    static final String YOUTUBE = "com.google.android.youtube";
    static final String NOTEBOOK = "com.google.android.apps.labs.language.tailwind";
    static final String CHROME = "com.android.chrome";
    static final List<String> ORDER = List.of(PODCAST, YOUTUBE, NOTEBOOK, CHROME);
    private final List<String> pages = new ArrayList<>();
    private String current;
    private String lastPlaying;
    private boolean initial = true;

    void update(boolean podcast, boolean podcastPlaying, java.util.Set<String> others, String playing) {
        pages.clear();
        for (String name : ORDER) {
            if (name.equals(PODCAST) ? podcast : others.contains(name)) pages.add(name);
        }
        if (podcastPlaying) playing = PODCAST;
        if (playing != null && !playing.equals(lastPlaying)) {
            initial = false;
            current = playing;
        }
        if (!pages.contains(current) || (initial && podcast)) {
            current = pages.isEmpty() ? null : pages.get(0);
            initial = !podcast;
        }
        lastPlaying = playing;
    }

    void choose(String name) {
        if (pages.contains(name)) {
            current = name;
            initial = false;
        }
    }

    int size() { return pages.size(); }
    int index() { return pages.indexOf(current); }
    String current() { return current; }
    String at(int index) { return pages.get(index); }

    static String label(String name) {
        if (PODCAST.equals(name)) return "AntennaPod";
        if (YOUTUBE.equals(name)) return "YouTube";
        if (NOTEBOOK.equals(name)) return "NotebookLM";
        return "X Spaces";
    }
}
