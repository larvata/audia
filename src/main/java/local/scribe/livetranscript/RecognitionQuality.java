package local.scribe.livetranscript;

import android.speech.RecognitionPart;
import java.util.ArrayList;
import java.util.List;
import local.scribe.livetranscript.EpisodeTranscript.Word;

final class RecognitionQuality {
    static ArrayList<String> hints(String... titles) {
        ArrayList<String> result = new ArrayList<>();
        for (String title : titles) {
            if (title == null || title.isBlank()) continue;
            for (String phrase : title.split("[|:·,()（）/–—]+")) {
                phrase = phrase.strip();
                if (phrase.length() >= 2 && phrase.length() <= 80 && !result.contains(phrase)) result.add(phrase);
                if (result.size() == 12) return result;
            }
        }
        return result;
    }

    // A single late outlier must not invalidate all subsequent words. Keep the
    // longest strictly increasing sequence of offsets, in recognition order.
    static boolean[] validOffsets(long[] times, long previous, long duration) {
        int[] tails = new int[times.length], parent = new int[times.length];
        int count = 0;
        boolean[] valid = new boolean[times.length];
        for (int i = 0; i < times.length; i++) {
            long time = times[i];
            if (time < 0 || time <= previous || time >= duration) continue;
            int lo = 0, hi = count;
            while (lo < hi) {
                int mid = (lo + hi) >>> 1;
                if (times[tails[mid]] < time) lo = mid + 1;
                else hi = mid;
            }
            if (lo < count && times[tails[lo]] == time) continue;
            parent[i] = lo == 0 ? -1 : tails[lo - 1];
            tails[lo] = i;
            if (lo == count) count++;
        }
        if (count == 0 || (count == 1 && times.length > 1 && allEqual(times))) return valid;
        for (int i = tails[count - 1]; i >= 0; i = parent[i]) valid[i] = true;
        // Adjacent tokens can share a timestamp. EpisodeTranscript.merge joins
        // distinct tokens at that offset and removes exact repetitions.
        for (int i = 1; i < times.length; i++) {
            if (valid[i - 1] && times[i] == times[i - 1]) valid[i] = true;
        }
        return valid;
    }

    private static boolean allEqual(long[] times) {
        for (long t : times) if (t != times[0]) return false;
        return true;
    }

    static boolean low(Word word) {
        return word.confidence > 0 && word.confidence <= RecognitionPart.CONFIDENCE_LEVEL_MEDIUM_LOW;
    }

    // Only correct a word between two agreeing neighbors. Retain original timing
    // so a second pass cannot shift or duplicate surrounding sentences.
    static void refine(List<Word> first, List<Word> retry, long start, long end) {
        for (int i = 1; i + 1 < first.size(); i++) {
            Word old = first.get(i);
            if (!low(old) || old.positionMs < start || old.positionMs >= end) continue;
            for (int j = 1; j + 1 < retry.size(); j++) {
                Word next = retry.get(j);
                if (next.confidence < RecognitionPart.CONFIDENCE_LEVEL_MEDIUM_HIGH
                        || Math.abs(old.positionMs - next.positionMs) > 300
                        || next.text.equalsIgnoreCase(first.get(i - 1).text)
                        || next.text.equalsIgnoreCase(first.get(i + 1).text)
                        || !agrees(first.get(i - 1), retry.get(j - 1))
                        || !agrees(first.get(i + 1), retry.get(j + 1))) continue;
                first.set(i, new Word(old.positionMs, old.endMs, next.text, next.confidence));
                break;
            }
        }
    }

    private static boolean agrees(Word a, Word b) {
        return Math.abs(a.positionMs - b.positionMs) <= 400 && a.text.equalsIgnoreCase(b.text);
    }

    static int score(List<Word> words) {
        int score = 0;
        for (Word word : words) score += word.confidence == 0 ? 3 : word.confidence;
        return score;
    }

    // Limit gain to 4x with headroom. Never change the shared overlap buffer.
    static byte[] boost(byte[] buffer, int from, int to) {
        byte[] copy = java.util.Arrays.copyOfRange(buffer, from, to);
        java.nio.ByteBuffer pcm = java.nio.ByteBuffer.wrap(copy).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int peak = 0;
        for (int i = 0; i < copy.length; i += 2) peak = Math.max(peak, Math.abs(pcm.getShort(i)));
        if (peak > 0 && peak < 26000) {
            double gain = Math.min(4, 26000.0 / peak);
            for (int i = 0; i < copy.length; i += 2) pcm.putShort(i, (short) Math.round(pcm.getShort(i) * gain));
        }
        return copy;
    }
}
