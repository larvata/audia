package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class JapaneseReadingsTest {
    @Test public void identifiesKanjiForRuby() {
        assertTrue(JapaneseReadings.hasKanji("今日は取り出す。"));
        assertTrue(JapaneseReadings.hasKanji("々"));
        assertFalse(JapaneseReadings.hasKanji("カタカナです。"));
    }

    @Test public void identifiesJapaneseTextByKana() {
        assertTrue(JapaneseReadings.hasKana("テスト中のAI"));
        assertTrue(JapaneseReadings.hasKana("部屋の中に"));
        assertFalse(JapaneseReadings.hasKana("中文 English"));
    }
}
