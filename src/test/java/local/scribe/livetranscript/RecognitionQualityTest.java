package local.scribe.livetranscript;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;
import local.scribe.livetranscript.EpisodeTranscript.Word;

public class RecognitionQualityTest {
    @Test public void retainsSpeechAroundInvalidOffsetsAndFutureOutliers() {
        assertArrayEquals(new boolean[]{true,false,true,false,true,true,false},
                RecognitionQuality.validOffsets(new long[]{0,-1,200,980,420,650,1000}, -1, 1000));
    }

    @Test public void keepsTiedTokensButFiltersPreviouslyPublishedOffsets() {
        assertArrayEquals(new boolean[]{false,false,true,true,true},
                RecognitionQuality.validOffsets(new long[]{0,100,150,150,200}, 100, 500));
        assertArrayEquals(new boolean[3], RecognitionQuality.validOffsets(new long[]{0,0,0}, -1, 500));
        assertArrayEquals(new boolean[]{true}, RecognitionQuality.validOffsets(new long[]{0}, -1, 500));
    }

    private static List<Word> phrase(String left, String middle, int confidence) {
        return new ArrayList<>(List.of(new Word(100, left), new Word(410, -1, middle, confidence),
                new Word(720, "episode")));
    }

    @Test public void strongerAlignedRetryCorrectsOnlyTheWeakWord() {
        var words = phrase("this", "weeks", 1);
        var retry = List.of(new Word(110,"This"), new Word(430,-1,"week’s",5), new Word(760,"episode"));
        RecognitionQuality.refine(words, retry, 300, 600);
        assertEquals("week’s", words.get(1).text);
        assertEquals(410, words.get(1).positionMs);
        assertEquals("this", words.get(0).text);
        assertEquals(3, words.size());
    }

    @Test public void unknownConfidenceAndUnrelatedRetriesLeaveOriginalAlone() {
        for (int value : new int[]{0,3,4,5}) {
            var words = phrase("this", "original", value);
            RecognitionQuality.refine(words, phrase("this","new",5), 0, 900);
            assertEquals("original", words.get(1).text);
        }
        var words = phrase("this", "original", 2);
        RecognitionQuality.refine(words, phrase("another","new",5), 0, 900);
        RecognitionQuality.refine(words, phrase("this","new",0), 0, 900);
        RecognitionQuality.refine(words, phrase("this","new",5), 0, 410);
        RecognitionQuality.refine(words, phrase("this","episode",5), 0, 900);
        assertEquals("original", words.get(1).text);
    }

    @Test public void quietAudioGetsGainWithoutChangingSharedSamples() {
        byte[] audio = {1,0,100,0,-100,-1,2,0};
        assertArrayEquals(new byte[]{-112,1,112,-2}, RecognitionQuality.boost(audio,2,6));
        assertEquals(100, audio[2]);
        byte[] loud = {0,-128,-1,127};
        assertArrayEquals(loud, RecognitionQuality.boost(loud,0,4));
        assertArrayEquals(new byte[4], RecognitionQuality.boost(new byte[4],0,4));
    }

    @Test public void titleHintsAreBoundedAndDeduplicated() {
        assertEquals(List.of("Audia","Road 96","ゲスト"),
                RecognitionQuality.hints("Audia", "Road 96 | Audia (ゲスト)", "", null));
    }

    @Test public void strongerGapReadingCanBeatMoreLowConfidenceWords() {
        assertTrue(RecognitionQuality.score(List.of(new Word(0,-1,"yes",5)))
                > RecognitionQuality.score(List.of(new Word(0,-1,"a",1), new Word(100,-1,"b",1))));
    }
}
