package local.scribe.livetranscript;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

// Compare only timestamped speech that exists in both recordings. A gap is not evidence.
final class SpaceMatch {
    private long lastConflictEnd = -1;

    boolean differs(EpisodeTranscript saved, List<EpisodeTranscript.Word> fresh) {
        if (saved == null || fresh.isEmpty()) return false;
        long start = fresh.get(0).positionMs;
        long end = fresh.get(fresh.size() - 1).positionMs;
        if (end - start < 1800 || start <= lastConflictEnd) return false;
        var previous = saved.wordsBetween(Math.max(0, start - 400), end + 400);
        if (previous.isEmpty()) return false;
        long from = Math.max(start, previous.get(0).positionMs);
        long to = Math.min(end, previous.get(previous.size() - 1).positionMs);
        if (to - from < 1500) return false;
        Set<String> a = pairs(previous, from, to);
        Set<String> b = pairs(fresh, from, to);
        int smaller = Math.min(a.size(), b.size());
        if (smaller < 10) return false;
        a.retainAll(b);
        double similarity = (double) a.size() / smaller;
        if (similarity >= 0.45) lastConflictEnd = -1;
        if (similarity >= 0.16) return false;
        boolean split = lastConflictEnd >= 0 || (smaller >= 24 && to - from >= 4000 && similarity < 0.09);
        lastConflictEnd = end;
        return split;
    }

    private static Set<String> pairs(List<EpisodeTranscript.Word> words, long from, long to) {
        StringBuilder text = new StringBuilder();
        for (var word : words) {
            if (word.positionMs >= from - 400 && word.positionMs <= to + 400) text.append(word.text);
        }
        int[] chars = Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .codePoints().filter(Character::isLetterOrDigit).toArray();
        Set<String> pairs = new HashSet<>();
        for (int i = 1; i < chars.length; i++) pairs.add(new String(chars, i - 1, 2));
        return pairs;
    }
}
