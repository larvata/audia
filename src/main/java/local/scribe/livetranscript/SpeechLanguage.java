package local.scribe.livetranscript;

import java.util.Locale;

enum SpeechLanguage {
    ENGLISH("en-US", "English"),
    JAPANESE("ja-JP", "Japanese"),
    CHINESE("zh-TW", "Chinese (Taiwan)");

    final String tag;
    final String label;

    SpeechLanguage(String tag, String label) {
        this.tag = tag;
        this.label = label;
    }

    // Android may emit hundreds of guesses, including weak guesses before speech starts.
    static final class Detection {
        private int confident;
        private final int[] votes = new int[values().length];

        void accept(String tag) {
            if (tag == null) return;
            confident++;
            String language = Locale.forLanguageTag(tag).getLanguage();
            if ("cmn".equals(language)) language = "zh";
            for (SpeechLanguage choice : values()) {
                if (choice.tag.startsWith(language + "-")) votes[choice.ordinal()]++;
            }
        }

        SpeechLanguage result() {
            for (SpeechLanguage choice : values()) {
                if (confident > 0 && votes[choice.ordinal()] * 4 >= confident * 3) return choice;
            }
            return null;
        }
    }
}
