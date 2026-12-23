package local.scribe.livetranscript;

import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class SpaceMatchTest {
    private static List<EpisodeTranscript.Word> speech(long start, String a, String b) {
        return List.of(new EpisodeTranscript.Word(start, a), new EpisodeTranscript.Word(start+2300, b));
    }

    @Test public void comparesOnlyOverlappingSpeech() {
        var saved = new EpisodeTranscript("a");
        saved.merge(0, 5000, speech(0, "Good MORNING!", "How are you?"));
        var check = new SpaceMatch();
        assertFalse(check.differs(saved, speech(60, "good", "morning how are you")));
        assertFalse(check.differs(saved, speech(7000, "Many different", "things today")));
        assertFalse(check.differs(saved, speech(0, "Oh", "no")));
        assertFalse(check.differs(saved, speech(0, "植物園へ行きましょう", "桜が咲いています")));
        assertFalse(check.differs(saved, speech(0, "植物園へ行きましょう", "桜が咲いています")));
    }

    @Test public void separatesAfterIndependentConflicts() {
        var saved = new EpisodeTranscript("a");
        saved.merge(0, 4900, speech(0, "今日は東京の駅で", "電車を待っています"));
        saved.merge(5000, 9000, speech(5000, "明日からは山に", "登る予定です"));
        var check = new SpaceMatch();
        assertFalse(check.differs(saved, speech(0, "everything is", "very quiet")));
        assertTrue(check.differs(saved, speech(5000, "a wonderful", "summer holiday")));
    }

    @Test public void strongLongMismatchSplitsButDoesNotReplaceExistingWords() {
        var saved = new EpisodeTranscript("a");
        saved.merge(0, 7000, List.of(new EpisodeTranscript.Word(0, "The current season begins"),
                new EpisodeTranscript.Word(6000, "with a visit to the mountains.")));
        var fresh = new EpisodeTranscript("b");
        var words = List.of(new EpisodeTranscript.Word(0, "今日は天気が良いので海まで遊びに行こうと思います"),
                new EpisodeTranscript.Word(6000, "皆さんの好きな食べ物は何ですか"));
        fresh.merge(0, 7000, words);
        assertTrue(new SpaceMatch().differs(saved, words));
        var merged = new EpisodeTranscript("group");
        merged.include(saved);
        merged.include(fresh);
        assertEquals(saved.display(7000).text, merged.display(7000).text);
    }
}
