package local.scribe.livetranscript;

import java.util.EnumMap;
import java.util.NavigableMap;

enum SoundKind {
    SPEECH("Speech", 0xff157560),
    MIX("Speech + music", 0xff23679c),
    SONG("Song", 0xffa32b72),
    MUSIC("Music", 0xff7041b6),
    LAUGHTER("Laughter", 0xffa44910),
    APPLAUSE("Applause", 0xff936400),
    COUGH("Cough", 0xffb43734),
    BIRD("Birds", 0xff43770f),
    AMBIENT("Ambient", 0xff286f82),
    OTHER("Other sound", 0xff795447),
    SILENCE("Silence", 0xff566579),
    UNKNOWN("Unclassified", 0xff717171),
    PENDING("Pending", 0xff676e70);

    final String label;
    final int color;

    SoundKind(String label, int color) {
        this.label = label;
        this.color = color;
    }

    boolean joins(SoundKind neighbor) {
        return this != SPEECH && this == neighbor;
    }

    // Zero-based indices in the bundled YAMNet label list. Scores are independent.
    private static float max(float[] scores, int first, int last) {
        float best = 0;
        for (int i = first; i <= last; i++) best = Math.max(best, scores[i]);
        return best;
    }

    static SoundKind classify(float[] scores) {
        float speech = max(scores, 0, 12);
        float music = max(scores, 132, 276);
        float singing = Math.max(max(scores, 24, 32), scores[249]);
        if (scores[494] >= .65f && Math.max(speech, music) < .25f) return SILENCE;
        if (singing >= .28f && (music >= .25f || singing > speech)) return SONG;
        if (max(scores, 13, 18) >= .35f) return LAUGHTER;
        if (Math.max(scores[58], scores[62]) >= .35f) return APPLAUSE;
        if (scores[42] >= .35f) return COUGH;
        if (max(scores, 106, 116) >= .35f) return BIRD;
        if (speech >= .32f && music >= .32f) return MIX;
        if (music >= .32f && music > speech) return MUSIC;
        if (speech >= .32f) return SPEECH;
        if (max(scores, 67, 131) >= .4f || max(scores, 277, 349) >= .4f
                || max(scores, 507, 515) >= .4f) return AMBIENT;
        return max(scores, 0, 499) >= .45f ? OTHER : UNKNOWN;
    }

    static SoundKind dominant(NavigableMap<Long, SoundKind> samples, long start, long end, boolean words) {
        SoundKind best = words ? SPEECH : UNKNOWN;
        if (samples.isEmpty() || end <= start) return best;
        var counts = new EnumMap<SoundKind, Integer>(SoundKind.class);
        int most = 0;
        for (SoundKind kind : samples.subMap(start, true, end, false).values()) {
            if (kind == UNKNOWN || (words && kind == SILENCE)) continue;
            int count = counts.merge(kind, 1, Integer::sum);
            if (count > most) {
                most = count;
                best = kind;
            }
        }
        return best;
    }
}
