# Audia feature ideas

Audia pairs spoken audio with a synchronized transcript. Keep the reading view quiet and put actions on the sentence or word they affect. Preserve a single tap on a sentence for replay.

## Available in v1.80

**Sentence study** opens on a long press. It translates and explains a sentence locally with Gemini Nano. English is the default. Results are cached in memory by sentence, language and task.

**Catch up** lets the listener browse the transcript while playback continues. Dragging or flinging the list pauses automatic scrolling indefinitely. Tap the double-chevron icon at the bottom right above the player to return to the current sentence and resume following playback. This leaves the audio position unchanged. Switching sources or episodes starts the new transcript in follow mode.

## Suggested priorities

These are proposals. The order reflects how often listeners could use each feature and how well it fits the existing player.

| Priority | Feature | Listener experience |
| --- | --- | --- |
| 1 | Word lookup | Long-press a word for its pronunciation, meaning and an explanation of how it is used in this sentence. Keep the original sentence visible. |
| 2 | Transcript search | Search the current episode for a word or phrase. Show matching sentences with timestamps and tap a result to play it. |
| 3 | Bookmarks | Save a sentence with its episode, source and timestamp. Return to that moment from a saved list. |
| 4 | Smart chapters | Suggest topic names and start times from the transcript. Tap a chapter to jump there. Flag sections where the transcript is incomplete. |

## More language practice ideas

- **Sentence looping** repeats a sentence a chosen number of times with an optional pause between repetitions.
- **Shadowing mode** pauses after each sentence so the listener can repeat it aloud before continuing.
- **Vocabulary collection** saves a word, its meaning, the sentence it came from and a timestamp for listening again.

## More listening ideas

- **Focus mode** dims surrounding sentences while keeping the current sentence, spoken word and furigana easy to read.
- **Transcript library** lets the listener search and read saved transcripts without opening a player. Offer replay when the source can reopen the episode.

## More AI ideas

- **Ask about a sentence** shares a selected line and nearby context with ChatGPT, including timestamps. The listener can type a question in the chat.
- **Listening quiz** creates comprehension questions about a chosen section. Reveal answers with timestamps for checking the original audio.
- **What did I miss?** summarizes the last few minutes before the current playback position and links back to key moments.

## Design considerations

- Prefer offline processing where practical. Explain what text will leave the phone before sharing with an AI provider.
- Keep playback-dependent actions available only when the current source supports them.
- Preserve the distinction between missing speech and audio that has yet to be transcribed. Make incomplete coverage visible in summaries and study aids.
