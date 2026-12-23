package local.scribe.livetranscript;

import org.junit.Test;
import java.util.TreeMap;
import static org.junit.Assert.assertEquals;

public class SoundKindTest {
    @Test public void onlyMatchingVisibleCategoriesJoin() {
        for (SoundKind kind : SoundKind.values()) {
            for (SoundKind neighbor : SoundKind.values()) {
                assertEquals(kind != SoundKind.SPEECH && kind == neighbor, kind.joins(neighbor));
            }
        }
    }

    @Test public void distinguishesSpeechOverMusicFromSinging() {
        float[] scores = new float[521];
        assertEquals(SoundKind.UNKNOWN, SoundKind.classify(scores));
        scores[132] = .8f;
        assertEquals(SoundKind.MUSIC, SoundKind.classify(scores));
        scores[0] = .7f;
        assertEquals(SoundKind.MIX, SoundKind.classify(scores));
        scores[24] = .55f;
        assertEquals(SoundKind.SONG, SoundKind.classify(scores));
    }

    @Test public void windowsDoNotBleedIntoAdjacentItems() {
        var labels = new TreeMap<Long, SoundKind>();
        labels.put(40L, SoundKind.SILENCE);
        labels.put(1000L, SoundKind.SONG);
        labels.put(1960L, SoundKind.SPEECH);
        labels.put(2920L, SoundKind.SONG);
        assertEquals(SoundKind.SILENCE, SoundKind.dominant(labels, 0, 1000, false));
        assertEquals(SoundKind.SONG, SoundKind.dominant(labels, 1000, 3000, true));
        assertEquals(SoundKind.SPEECH, SoundKind.dominant(labels, 3000, 4000, true));
        assertEquals(SoundKind.UNKNOWN, SoundKind.dominant(labels, 3000, 4000, false));
    }

    @Test public void cachedAudioChangesTheLabelWithoutChangingWordsOrTiming() {
        var transcript = EpisodeTranscript.restored("test", java.util.List.of(new EpisodeTranscript.Range(0, 2000)),
                java.util.List.of(new EpisodeTranscript.Range(0, 2000)), java.util.List.of(
                        new EpisodeTranscript.Word(0, 1800, "Hello.")), java.util.List.of());
        var before = transcript.display(2000).sections.get(0);
        assertEquals(SoundKind.SPEECH, before.sound);
        transcript.addSounds(java.util.Map.of(480L, SoundKind.MIX));
        var after = transcript.display(2000).sections.get(0);
        assertEquals(SoundKind.MIX, after.sound);
        assertEquals(before.text, after.text);
        assertEquals(before.replayPositionMs, after.replayPositionMs);
    }

    @Test public void scanStatusDistinguishesMissingPartialAndCompleteAudio() {
        var transcript = new EpisodeTranscript("test");
        transcript.recordCapturedAudio(0, 3840);
        assertEquals("Sounds not scanned", transcript.soundScanStatus());
        transcript.addSounds(java.util.Map.of(480L, SoundKind.UNKNOWN, 3360L, SoundKind.SPEECH));
        assertEquals("Sounds partly scanned", transcript.soundScanStatus());
        transcript.addSounds(java.util.Map.of(1440L, SoundKind.MUSIC, 2400L, SoundKind.SONG));
        assertEquals("Saved audio scanned to 0:03", transcript.soundScanStatus());
    }

    @Test public void repeatedResumeKeepsThePreviousSoundScanBoundary() {
        var transcript = new EpisodeTranscript("test");
        transcript.recordCapturedAudio(0, 1920);
        assertEquals(0, transcript.scanResumePoint());
        transcript.addSounds(java.util.Map.of(480L, SoundKind.SPEECH, 1440L, SoundKind.MUSIC));
        assertEquals(1920, transcript.scanResumePoint());
        transcript.recordCapturedAudio(1920, 9600);
        transcript.addSounds(java.util.Map.of(7200L, SoundKind.SONG));
        assertEquals(1920, transcript.scanResumePoint());
        assertEquals("Sounds partly scanned", transcript.soundScanStatus());
    }

    @Test public void offersScanForSavedWordsEvenWithoutCapturedAudio() {
        var transcript = EpisodeTranscript.restored("test", java.util.List.of(new EpisodeTranscript.Range(0, 3840)),
                java.util.List.of(), java.util.List.of(new EpisodeTranscript.Word(0, 200, "Hi.")), java.util.List.of());
        assertEquals(false, new EpisodeTranscript("empty").needsSoundScan(3840));
        assertEquals(true, transcript.needsSoundScan(3840));
        transcript.addSounds(java.util.Map.of(480L, SoundKind.SPEECH));
        assertEquals(true, transcript.needsSoundScan(3840));
        transcript.addSounds(java.util.Map.of(1440L, SoundKind.SPEECH, 2400L, SoundKind.MUSIC, 3360L, SoundKind.MIX));
        assertEquals(false, transcript.needsSoundScan(3840));
    }
}
