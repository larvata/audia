package local.scribe.livetranscript;

import org.junit.Test;
import static org.junit.Assert.*;

public class SentenceStudyTest {
    @Test public void usesEnglishByDefaultAndKeepsOriginalForAnalysis() {
        assertEquals("English",SentenceStudy.LANGUAGES[0]);
        String sentence = "昨日、日本語を勉強しました。";
        String translation = SentenceStudy.prompt(sentence,"English",false);
        String grammar = SentenceStudy.prompt(sentence,"English",true);
        assertTrue(translation.endsWith(sentence));
        assertTrue(grammar.endsWith(sentence));
        assertTrue(grammar.contains("particles"));
        assertNotEquals(translation,grammar);
        assertNotEquals(translation,SentenceStudy.prompt(sentence,"Simplified Chinese",false));
    }

    @Test public void keepsWordsAndRemovesMarkdown() {
        assertEquals("Lesson\n• を marks the object.", SentenceStudy.clean("## Lesson\n* **を** marks the object. "));
    }
}
