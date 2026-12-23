# AntennaPod pronunciation practice

## Goal

Help English learners hear the original pronunciation in a podcast they already listen to. The learner plays an episode in AntennaPod and taps Start in the companion app to follow its live transcript. Tapping a sentence jumps AntennaPod to its first timed word and starts playback if it was paused.

Transcription continues during replay. The app keeps one transcript ordered by episode position. It adds text for uncovered audio and preserves text already in the transcript.

## Expected behavior

- A learner listens through the first 10% of an episode, then seeks to 50%. The transcript shows text near the beginning and around 50%, with an untranscribed gap in between.
- The learner seeks back into the gap and listens. New text fills the gap in episode order. Sections the learner has yet to hear remain gaps.
- The learner taps an earlier sentence several times. They hear the original audio each time, while the sentence appears once in the transcript.
- Playback eventually reaches new audio. Its transcript appears automatically, without a separate resume step.

## What the prototype established

The Pixel 7a test confirmed that Android playback capture can feed the on-device recognizer without microphone input. A separate segmented recognition test processed an 86.30-second audio sample in one recognition session. The current prototype requests automatic punctuation and displays a new line after each period.

The Pixel 7a also confirmed direct Media3 controller access to the loaded AntennaPod episode, including seek and play. During segmented playback capture, the on-device recognizer returned finalized session-relative word timestamps. [AntennaPod playback service declaration](https://raw.githubusercontent.com/AntennaPod/AntennaPod/develop/playback/service/src/main/AndroidManifest.xml) · [Android Media3 controller guide](https://developer.android.com/media/media3/session/connect-to-media-app) · [Android word timing API](https://developer.android.com/reference/android/speech/RecognizerIntent#EXTRA_REQUEST_WORD_TIMING)

## Integration design

1. **Connect to AntennaPod.** Use a direct Media3 controller for the exported playback service. Read the current media item ID, playback position, speed, and available seek commands. Use the media item ID to associate the transcript with the episode and check that the same episode is loaded before every replay command.
2. **Capture and align audio.** Reuse the prototype’s audio-only MediaProjection flow, filter playback capture to AntennaPod’s UID, and request word timings with `EXTRA_REQUEST_WORD_TIMING`. Read `RecognitionPart` from finalized results. Its timestamp is relative to the recognition session, so map captured audio frame times and AntennaPod position samples using the same monotonic clock. [Playback capture UID filter](https://developer.android.com/reference/android/media/AudioPlaybackCaptureConfiguration.Builder#addMatchingUid(int)) · [RecognitionPart timestamp](https://developer.android.com/reference/android/speech/RecognitionPart#getTimestampMillis())
3. **Handle playback changes.** Start a new alignment interval after a seek, pause, buffering event, or speed change. At a seek, split recognizer input at the discontinuity and keep any delayed results associated with the interval that supplied their audio. Only reliably aligned finalized words enter the seekable transcript.
4. **Merge into the episode transcript.** Save finalized timed words and merged coverage ranges locally for each episode. Insert only the uncovered portion of a result, including results that overlap the edge of a covered range. Publish each finalized result while recognition continues and preserve the original text for covered audio. Count silence within a cleanly finalized audio span as covered. Leave ambiguous or unfinished spans eligible for later transcription.
5. **Replay a selection.** Group finalized words into sentences using recognizer punctuation. Show each sentence on its own row and use that row as the replay target. Seek to its first timed word. If AntennaPod changes episodes, end the current capture and require a new Start for the new episode.

## Acceptance checks

- Confirm on the Pixel 7a that the controller can read and seek the loaded AntennaPod episode and that finalized recognition results contain usable word offsets.
- Play the first 10% of a test episode, seek to 50%, then return to the gap. Confirm both ranges appear at the right positions and that later listening fills the gap in order.
- Replay the same sentence repeatedly, then continue into new audio. Confirm the sentence appears once and new text is added automatically. Include a recognition result that crosses from covered audio into an uncovered range.
- Check known speech markers at 1× and 1.5× playback. Target alignment within 500 ms and confirm the selected speech is audible after tapping a sentence.
- Exercise buffering, pauses, rapid seeks, delayed recognition results, and episode changes. Confirm results land in the correct range and a tap always targets the episode associated with the transcript.

## First-version scope

Android 14 or later, English (US), local AntennaPod playback, and AntennaPod’s **Skip Silence** setting off during synced replay. Each episode has a saved local transcript that fills in as the learner listens.
