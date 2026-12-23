package local.scribe.livetranscript;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

final class EpisodeTranscript {
    private static final long MAX_ESTIMATED_WORD_MS = 1_100;
    private static final long MAX_HIDDEN_GAP_MS = 350;
    private static final long REPLAY_BOUNDARY_TOLERANCE_MS = 500;
    private static final Pattern WORD_PUNCTUATION = Pattern.compile("[\\p{P}\\s]+");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?。！？]+[\"'”’)]*$");
    static final class Word {
        final long positionMs;
        final long endMs;
        final String text;

        Word(long positionMs, String text) {
            this(positionMs, -1, text);
        }

        // Transient recognizer evidence. Saved transcripts do not need this field.
        final int confidence;
        final int engine;

        Word(long positionMs, long endMs, String text) {
            this(positionMs, endMs, text, 0);
        }

        Word(long positionMs, long endMs, String text, int confidence) {
            this(positionMs, endMs, text, confidence, TranscriptEngine.LOCAL);
        }

        Word(long positionMs, long endMs, String text, int confidence, int engine) {
            this.engine = engine;
            this.confidence = confidence;
            this.positionMs = positionMs;
            this.endMs = endMs;
            this.text = text;
        }
    }

    static final class Range {
        final long startMs;
        final long endMs;

        Range(long startMs, long endMs) {
            this.startMs = startMs;
            this.endMs = endMs;
        }
    }

    static String gapLabel(Range gap) {
        long ms = gap.endMs - gap.startMs;
        if (ms < 100) return "<0.1 s gap";
        long tenths = Math.round(ms / 100.0);
        if (tenths < 100 && tenths % 10 != 0) return tenths / 10 + "." + tenths % 10 + " s gap";
        long seconds = Math.round(ms / 1000.0);
        if (seconds < 60) return seconds + " s gap";
        long minutes = seconds / 60;
        if (minutes < 60) return minutes + " min" + (seconds % 60 == 0 ? "" : " " + seconds % 60 + " s") + " gap";
        return minutes / 60 + " h" + (minutes % 60 == 0 ? "" : " " + minutes % 60 + " min") + " gap";
    }

    static final class Change {
        final Range coverage;
        final List<Word> words;
        final List<Long> sentenceBreaks;

        Change(Range coverage, List<Word> words, List<Long> sentenceBreaks) {
            this.coverage = coverage;
            this.words = List.copyOf(words);
            this.sentenceBreaks = List.copyOf(sentenceBreaks);
        }
    }

    static final class WordSpan {
        final long startMs;
        final long endMs;
        final int start;
        final int end;

        WordSpan(long startMs, long endMs, int start, int end) {
            this.startMs = startMs;
            this.endMs = endMs;
            this.start = start;
            this.end = end;
        }
    }

    static final class Section {
        final String text;
        final long replayPositionMs;
        final Range gap;
        final List<WordSpan> wordSpans;
        final boolean unfinished;
        SoundKind sound = SoundKind.SPEECH;

        Section(String text, long replayPositionMs, Range gap, List<WordSpan> wordSpans) {
            this(text, replayPositionMs, gap, wordSpans, false);
        }

        private Section(String text, long replayPositionMs, Range gap, List<WordSpan> wordSpans, boolean unfinished) {
            this.unfinished = unfinished;
            this.text = text;
            this.replayPositionMs = replayPositionMs;
            this.gap = gap;
            this.wordSpans = List.copyOf(wordSpans);
        }

        WordSpan wordAt(long positionMs) {
            WordSpan current = null;
            for (WordSpan word : wordSpans) {
                if (word.startMs > positionMs) break;
                current = word;
            }
            return current != null && positionMs < current.endMs ? current : null;
        }

        boolean showScrollbarMarker() {
            return gap != null && gap.endMs - gap.startMs >= 5000;
        }

        boolean highlightGap() {
            return gap != null && gap.endMs - gap.startMs >= 1000;
        }

        long playbackPositionMs() {
            return gap == null ? replayPositionMs : gap.startMs;
        }
    }

    static final class Draft {
        final Section section;
        final long positionMs;

        Draft(String text, long positionMs) {
            section = new Section(text, -1, null, List.of());
            this.positionMs = positionMs;
        }
    }

    static final class Display {
        static final Display EMPTY = new Display(null, List.of());
        final String episodeId;
        final String text;
        final List<Section> sections;
        final boolean hasSpeech;
        final boolean japanese;


        Display(String episodeId, List<Section> sections) {
            this.episodeId = episodeId;
            this.sections = List.copyOf(sections);
            StringBuilder plainText = new StringBuilder();
            boolean speech = false;
            for (Section section : sections) {
                if (plainText.length() != 0) plainText.append('\n');
                plainText.append(section.text);
                speech |= section.gap == null;
            }
            text = plainText.toString();
            japanese = JapaneseReadings.hasKana(text);
            hasSpeech = speech;
        }

        Range remainingAudio() {
            if (!hasSpeech || sections.isEmpty()) return null;
            Section last = sections.get(sections.size() - 1);
            // The downloaded track and the player can disagree slightly at EOF.
            return last.unfinished && last.gap.endMs - last.gap.startMs > LocalTranscriber.DURATION_TOLERANCE_MS
                    ? last.gap : null;
        }

        boolean hasText(Draft draft) {
            return hasSpeech || draft != null;
        }

        boolean atBottom(long positionMs, Draft draft) {
            if (positionMs < 0) return false;
            if (sections.isEmpty()) return draft != null && positionMs >= draft.positionMs;
            Section last = sections.get(sections.size() - 1);
            // A draft inside the unfinished tail and its footer share the bottom
            // interval. A draft after the final sentence starts a new row.
            long start = last.playbackPositionMs();
            if (draft != null && (last.gap == null || draft.positionMs >= last.gap.endMs)) {
                start = Math.max(start, draft.positionMs);
            }
            return positionMs >= start;
        }

        int sectionAt(long positionMs) {
            if (sections.isEmpty()) return -1;
            int low = 0;
            int high = sections.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (sections.get(middle).playbackPositionMs() <= positionMs) low = middle + 1;
                else high = middle;
            }
            return low - 1;
        }

        int draftIndex(long positionMs) {
            for (int index = 0; index < sections.size(); index++) {
                Section section = sections.get(index);
                if (section.replayPositionMs > positionMs
                        || (section.gap != null && section.gap.endMs > positionMs)) return index;
            }
            return sections.size();
        }
    }

    final String episodeId;
    private final TreeMap<Long, Long> coverage = new TreeMap<>();
    private final TreeMap<Long, Long> capturedAudio = new TreeMap<>();
    final TreeMap<Long, SoundKind> sounds = new TreeMap<>();
    private final TreeMap<Long, Word> words = new TreeMap<>();
    private final TreeSet<Long> sentenceBreaks = new TreeSet<>();
    private Display display;
    private long displayDuration;
    private boolean liveDisplay;

    EpisodeTranscript(String episodeId) {
        this.episodeId = episodeId;
    }

    static EpisodeTranscript restored(String episodeId, List<Range> finalizedRanges,
            List<Range> capturedRanges, List<Word> finalizedWords, List<Long> savedSentenceBreaks) {
        EpisodeTranscript transcript = new EpisodeTranscript(episodeId);
        for (Range range : finalizedRanges) transcript.coverage.put(range.startMs, range.endMs);
        for (Range range : capturedRanges) transcript.capturedAudio.put(range.startMs, range.endMs);
        for (Word word : finalizedWords) transcript.words.put(word.positionMs, word);
        transcript.sentenceBreaks.addAll(savedSentenceBreaks);
        return transcript;
    }

    Change merge(long startMs, long endMs, List<Word> finalized) {
        if (startMs < 0 || endMs <= startMs) return null;
        Map.Entry<Long, Long> existing = coverage.floorEntry(startMs);
        if (existing != null && existing.getValue() >= endMs) return null;
        List<Long> newBreaks = preserveGapBoundaries(startMs, endMs);
        TreeMap<Long, Word> added = new TreeMap<>();
        for (Word word : finalized) {
            if (word.positionMs < startMs || word.positionMs >= endMs) continue;
            existing = coverage.floorEntry(word.positionMs);
            if (existing != null && existing.getValue() > word.positionMs) continue;
            if (isReplayDuplicate(word, startMs, existing, coverage.higherEntry(word.positionMs))) continue;
            added.merge(word.positionMs, word, (first, next) ->
                    new Word(first.positionMs, Math.max(first.endMs, next.endMs),
                            sameWord(first, next) ? first.text : first.text + " " + next.text, 0, first.engine | next.engine));
        }
        words.putAll(added);
        addRange(coverage, startMs, endMs);
        display = null;
        return new Change(new Range(startMs, endMs), new ArrayList<>(added.values()), newBreaks);
    }

    Change preserveTappedGap(Range gap) {
        List<Long> newBreaks = new ArrayList<>();
        addGapBoundaries(gap, newBreaks);
        if (newBreaks.isEmpty()) return null;
        display = null;
        return new Change(null, List.of(), newBreaks);
    }

    private List<Long> preserveGapBoundaries(long startMs, long endMs) {
        List<Long> newBreaks = new ArrayList<>();
        Map.Entry<Long, Long> left = coverage.floorEntry(startMs);
        long gapStart = left == null ? 0 : left.getValue();
        for (Map.Entry<Long, Long> right = coverage.higherEntry(startMs);
                right != null && gapStart < endMs; right = coverage.higherEntry(right.getKey())) {
            Range gap = new Range(gapStart, right.getKey());
            if (!sentenceBreaks.contains(gap.endMs) && !isSmallCapturedGap(gap)) {
                addGapBoundaries(gap, newBreaks);
            }
            gapStart = right.getValue();
        }
        return newBreaks;
    }

    private void addGapBoundaries(Range gap, List<Long> added) {
        if (gap.startMs > 0 && words.lowerKey(gap.startMs) != null && sentenceBreaks.add(gap.startMs)) {
            added.add(gap.startMs);
        }
        if (words.ceilingKey(gap.endMs) != null && sentenceBreaks.add(gap.endMs)) {
            added.add(gap.endMs);
        }
    }

    private boolean isReplayDuplicate(Word candidate, long resultStartMs,
            Map.Entry<Long, Long> left, Map.Entry<Long, Long> right) {
        long position = candidate.positionMs;
        if (left != null && (right != null || resultStartMs < left.getValue() || sentenceBreaks.contains(left.getValue()))
                && position - left.getValue() < REPLAY_BOUNDARY_TOLERANCE_MS
                && hasMatchingWord(candidate, Math.max(left.getKey(), position - REPLAY_BOUNDARY_TOLERANCE_MS),
                        left.getValue() - 1)) {
            return true;
        }
        return right != null && right.getKey() - position <= REPLAY_BOUNDARY_TOLERANCE_MS
                && hasMatchingWord(candidate, right.getKey(),
                        Math.min(right.getValue() - 1, position + REPLAY_BOUNDARY_TOLERANCE_MS));
    }

    private boolean hasMatchingWord(Word candidate, long startMs, long endMs) {
        if (endMs < startMs) return false;
        for (Word saved : words.subMap(startMs, true, endMs, true).values()) {
            if (sameWord(candidate, saved)) return true;
        }
        return false;
    }

    private static boolean sameWord(Word first, Word second) {
        String normalized = WORD_PUNCTUATION.matcher(first.text.toLowerCase(Locale.ROOT)).replaceAll("");
        return !normalized.isEmpty()
                && normalized.equals(WORD_PUNCTUATION.matcher(second.text.toLowerCase(Locale.ROOT)).replaceAll(""));
    }

    List<Word> wordsBetween(long start, long end) {
        return new ArrayList<>(words.subMap(start, true, end, true).values());
    }

    long savedAudioEnd() {
        // Remote and older transcripts may only have word coverage.
        long captured = capturedAudio.isEmpty() ? 0 : capturedAudio.lastEntry().getValue();
        return coverage.isEmpty() ? captured : Math.max(captured, coverage.lastEntry().getValue());
    }

    boolean transcriptionFinished(long durationMs) {
        // The same unfinished tail drives Resume. Interior gaps can remain after a full pass.
        return durationMs > 0 && hasSpeech() && savedAudioEnd() > 0
                && display(durationMs).remainingAudio() == null;
    }

    boolean needsSoundScan(long durationMs) {
        return transcriptionFinished(durationMs) && scannedThrough() == 0;
    }

    String soundScanStatus() {
        if (sounds.isEmpty()) return "Sounds not scanned";
        long end = scannedThrough();
        return end == 0 ? "Sounds partly scanned" : "Saved audio scanned to " + clockTime(end);
    }

    long scannedThrough() {
        if (sounds.isEmpty()) return 0;
        long end = savedAudioEnd();
        return end > 0 && scanResumePoint() == end ? end : 0;
    }

    // After a second pause, speech may have advanced beyond the last continuous sound scan.
    long scanResumePoint() {
        long end = savedAudioEnd();
        long previous = 0;
        for (long center : sounds.keySet()) {
            if (center - previous > 1440) break;
            previous = center;
        }
        if (previous == 0) return 0;
        return end - previous <= 1200 ? end : previous + 480;
    }

    void addSounds(java.util.Map<Long, SoundKind> labels) {
        sounds.putAll(labels);
        display = null;
    }

    void include(EpisodeTranscript run) {
        sounds.putAll(run.sounds);
        run.capturedAudio.forEach(this::recordCapturedAudio);
        sentenceBreaks.addAll(run.sentenceBreaks);
        run.coverage.forEach((start, end) -> merge(start, end,
                new ArrayList<>(run.words.subMap(start, true, end, false).values())));
        display = null;
    }

    boolean hasSpeech() { return !words.isEmpty(); }

    boolean hasFinalizedCoverage() {
        return !coverage.isEmpty();
    }

    boolean reopenGap(Range gap) {
        if (gap.startMs >= gap.endMs || !words.subMap(gap.startMs, true, gap.endMs, false).isEmpty()) return false;
        Map.Entry<Long, Long> span = coverage.floorEntry(gap.startMs);
        if (span == null || span.getValue() <= gap.startMs) span = coverage.ceilingEntry(gap.startMs);
        boolean changed = false;
        while (span != null && span.getKey() < gap.endMs) {
            long start = span.getKey();
            long end = span.getValue();
            coverage.remove(start);
            if (start < gap.startMs) coverage.put(start, gap.startMs);
            if (end > gap.endMs) coverage.put(gap.endMs, end);
            changed = true;
            span = coverage.higherEntry(start);
        }
        if (changed) display = null;
        return changed;
    }

    List<Range> finalizedRanges() {
        List<Range> ranges = new ArrayList<>(coverage.size());
        coverage.forEach((start, end) -> ranges.add(new Range(start, end)));
        return ranges;
    }

    boolean isUncovered(long startMs, long endMs) {
        Map.Entry<Long, Long> preceding = coverage.floorEntry(startMs);
        if (preceding != null && preceding.getValue() > startMs) return false;
        Long following = coverage.ceilingKey(startMs);
        return following == null || following >= endMs;
    }

    boolean needsSpaceCapture(long durationMs) {
        if (durationMs <= 0) return true;
        // Silence can be captured without producing any words.
        var ranges = capturedAudio.isEmpty() ? coverage : capturedAudio;
        long cursor = 0;
        for (var span : ranges.entrySet()) {
            if (span.getKey() - cursor > MAX_HIDDEN_GAP_MS) return true;
            cursor = span.getValue();
            if (cursor >= durationMs - MAX_HIDDEN_GAP_MS) return false;
        }
        return true;
    }

    void recordCapturedAudio(long startMs, long endMs) {
        if (endMs <= startMs) return;
        addRange(capturedAudio, startMs, endMs);
        // Live PCM arrives every 50 ms. Only finalized changes should rebuild the live list.
        if (!liveDisplay) display = null;
    }

    private static void addRange(TreeMap<Long, Long> ranges, long startMs, long endMs) {
        Map.Entry<Long, Long> left = ranges.floorEntry(startMs);
        if (left != null && left.getValue() >= startMs) {
            startMs = left.getKey();
            endMs = Math.max(endMs, left.getValue());
            ranges.remove(left.getKey());
        }
        Map.Entry<Long, Long> right;
        while ((right = ranges.ceilingEntry(startMs)) != null && right.getKey() <= endMs) {
            endMs = Math.max(endMs, right.getValue());
            ranges.remove(right.getKey());
        }
        ranges.put(startMs, endMs);
    }

    final class FinalizedAudio {
        private long coveredThroughMs;
        private boolean contiguous = true;

        FinalizedAudio(long startMs) {
            coveredThroughMs = startMs;
        }

        Change append(List<Word> finalized) {
            if (finalized.isEmpty()) return null;
            long startMs = contiguous ? coveredThroughMs : finalized.get(0).positionMs;
            long endMs = finalized.get(finalized.size() - 1).positionMs + 1;
            Change change = merge(startMs, endMs, finalized);
            coveredThroughMs = endMs;
            contiguous = true;
            return change;
        }

        void markUncertain() {
            contiguous = false;
        }

        Change finish(long endMs) {
            return contiguous ? merge(coveredThroughMs, endMs, List.of()) : null;
        }
    }

    Display display(long durationMs) {
        return display(durationMs, false);
    }

    Display display(long durationMs, boolean live) {
        if (display != null && durationMs == displayDuration && liveDisplay == live) return display;
        liveDisplay = live;
        List<Range> gaps = gaps(durationMs);
        gaps.removeIf(this::isSmallCapturedGap);
        List<Section> sections = new ArrayList<>();
        List<Word> sentence = new ArrayList<>();
        int gapIndex = 0;
        Iterator<Long> boundaries = sentenceBreaks.iterator();
        Long boundary = boundaries.hasNext() ? boundaries.next() : null;
        for (Word word : words.values()) {
            while (gapIndex < gaps.size() && gaps.get(gapIndex).endMs <= word.positionMs) {
                appendSentence(sections, sentence);
                sections.add(gapSection(gaps.get(gapIndex++)));
            }
            while (boundary != null && boundary <= word.positionMs) {
                appendSentence(sections, sentence);
                boundary = boundaries.hasNext() ? boundaries.next() : null;
            }
            sentence.add(word);
            if (SENTENCE_END.matcher(word.text).find()) appendSentence(sections, sentence);
        }
        appendSentence(sections, sentence);
        while (gapIndex < gaps.size()) {
            Range gap = gaps.get(gapIndex++);
            if (gap.endMs != durationMs || words.isEmpty()) {
                sections.add(gapSection(gap));
                continue;
            }
            long attempted = live || capturedAudio.isEmpty() ? 0 : capturedAudio.lastEntry().getValue();
            long boundaryMs = Math.max(gap.startMs, Math.min(attempted, durationMs));
            if (boundaryMs > gap.startMs) sections.add(gapSection(new Range(gap.startMs, boundaryMs)));
            if (boundaryMs < durationMs) {
                String label = clockTime(durationMs - boundaryMs + 999) + " left to transcribe";
                sections.add(new Section(label, -1, new Range(boundaryMs, durationMs), List.of(), true));
            }
        }
        for (Section section : sections) {
            if (section.unfinished) section.sound = SoundKind.PENDING;
            else {
                boolean speech = section.gap == null;
                long end = speech ? section.wordSpans.get(section.wordSpans.size() - 1).endMs : section.gap.endMs;
                section.sound = SoundKind.dominant(sounds, section.playbackPositionMs(), end, speech);
            }
        }
        displayDuration = durationMs;
        display = new Display(episodeId, sections);
        return display;
    }

    private void appendSentence(List<Section> sections, List<Word> sentence) {
        if (sentence.isEmpty()) return;
        StringBuilder text = new StringBuilder();
        List<WordSpan> spans = new ArrayList<>(sentence.size());
        for (Word word : sentence) {
            if (text.length() != 0 && !(isCjk(text.codePointBefore(text.length())) && isCjk(word.text.codePointAt(0)))) {
                text.append(' ');
            }
            int start = text.length();
            text.append(word.text);
            long endMs = word.endMs > word.positionMs ? word.endMs : word.positionMs + MAX_ESTIMATED_WORD_MS;
            Long nextStartMs = words.higherKey(word.positionMs);
            if (nextStartMs != null) endMs = Math.min(endMs, nextStartMs);
            spans.add(new WordSpan(word.positionMs, endMs, start, text.length()));
        }
        sections.add(new Section(text.toString(), sentence.get(0).positionMs, null, spans));
        sentence.clear();
    }

    static boolean isCjk(int codePoint) {
        Character.UnicodeScript script = Character.UnicodeScript.of(codePoint);
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA || codePoint == '。' || codePoint == '、'
                || codePoint == '！' || codePoint == '？';
    }

    private boolean isSmallCapturedGap(Range gap) {
        if (gap.startMs == 0 || !coverage.containsKey(gap.endMs)
                || gap.endMs - gap.startMs > MAX_HIDDEN_GAP_MS) return false;
        Map.Entry<Long, Long> captured = capturedAudio.floorEntry(gap.startMs);
        return captured != null && captured.getValue() >= gap.endMs;
    }

    private static Section gapSection(Range gap) {
        String label = "Untranscribed " + formatTime(gap.startMs) + "–" + formatTime(gap.endMs);
        return new Section(label, -1, gap, List.of());
    }

    private static String formatTime(long ms) {
        return ms >= 3_600_000 ? clockTime(ms) : clockTime(ms) + "." + (ms / 100 % 10);
    }

    static String clockTime(long ms) {
        long seconds = ms / 1000;
        if (seconds >= 3600) {
            return String.format(Locale.US, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60);
        }
        return String.format(Locale.US, "%d:%02d", seconds / 60, seconds % 60);
    }

    List<Range> gaps(long durationMs) {
        List<Range> gaps = new ArrayList<>();
        long cursor = 0;
        for (Map.Entry<Long, Long> span : coverage.entrySet()) {
            if (cursor < span.getKey()) gaps.add(new Range(cursor, span.getKey()));
            cursor = span.getValue();
        }
        if (cursor < durationMs) gaps.add(new Range(cursor, durationMs));
        return gaps;
    }
}
