package local.scribe.livetranscript;

import java.util.regex.Pattern;

final class JapaneseReadings {
    private static final Pattern KANJI = Pattern.compile("[\\p{IsHan}々]+");
    private static final Pattern KANA = Pattern.compile("[ぁ-ゖァ-ヺ]");
    private JapaneseReadings() {}

    static boolean hasKana(String text) { return KANA.matcher(text).find(); }
    static boolean hasKanji(String text) { return KANJI.matcher(text).find(); }

    static final class Reading {
        final int start, end;
        final String kana;
        Reading(int start, int end, String kana) {
            this.start = start;
            this.end = end;
            this.kana = kana;
        }
    }
}
