package local.scribe.livetranscript;

import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;
import static local.scribe.livetranscript.SourcePager.*;

public class SourcePagerTest {
    @Test public void manualSelectionSurvivesPollingWhilePodcastPlays() {
        SourcePager pages = new SourcePager();
        pages.update(true, true, Set.of(YOUTUBE, NOTEBOOK, CHROME), null);
        assertEquals(4, pages.size());
        assertEquals(PODCAST, pages.at(0));
        pages.choose(YOUTUBE);
        pages.update(true, true, Set.of(CHROME, NOTEBOOK, YOUTUBE), null);
        assertEquals(1, pages.index());
        pages.update(true, false, Set.of(CHROME, YOUTUBE), CHROME);
        assertEquals(CHROME, pages.current());
        pages.choose(PODCAST);
        pages.update(true, false, Set.of(CHROME, YOUTUBE), CHROME);
        assertEquals(PODCAST, pages.current());
    }

    @Test public void removesLostSessionsAndHandlesDelayedPodcastBinding() {
        SourcePager pages = new SourcePager();
        pages.update(false, false, Set.of(YOUTUBE), null);
        assertEquals(YOUTUBE, pages.current());
        pages.update(true, false, Set.of(YOUTUBE), null);
        assertEquals(PODCAST, pages.current());
        pages.choose(YOUTUBE);
        pages.update(true, false, Set.of(), null);
        assertEquals(PODCAST, pages.current());
        pages.update(false, false, Set.of(), null);
        assertEquals(-1, pages.index());
    }
}
