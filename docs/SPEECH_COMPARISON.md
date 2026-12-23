# Pixel 10 Pro speech comparison

## Decision for Audia v1.84

Use Android’s on-device SpeechRecognizer for all local transcription, including downloads, live playback, gap recovery and resumed episodes. The app no longer includes the ML Kit advanced speech dependency, the Quality selector or engine labels. Previously saved text and timestamps stay in place. Gemini Nano still handles offline grammar and translation. Remote Gemini transcription remains separate.

On the three-minute hybrid test, selective retries brought processing down to 128 seconds, versus 36 seconds for the standard recognizer. Retrying every mismatch took 176 seconds and increased disagreement with the independent transcript. Neither experiment established enough accuracy benefit to justify the extra processing and alignment complexity. The hybrid code remains an offline experiment under `tools/`.

## Full episode test

On December 12, 2026, a temporary test app ran both recognizers on the Pixel 10 Pro running Android 17. The input was the entire AntennaPod download of “Hermes Agent OS Changes Everything!” (20 minutes 36.95 seconds), decoded once to 16 kHz mono 16-bit PCM. Both runs used the same audio. Audia’s saved transcript was untouched.

| Measure | Android on-device SpeechRecognizer | ML Kit advanced |
|---|---:|---:|
| Elapsed recognition time | 4 min 26 s | 21 min 50 s |
| Normalized word tokens | 3,618 | 3,597 |
| Word disagreement with offline reference | 3.52% | 2.72% |
| Median absolute timestamp difference | 120 ms | 102 ms |
| 95th percentile absolute timestamp difference | 580 ms | 373 ms |
| Long gaps detected | 0 | 0 |
| Battery temperature, start to finish | 28.2 to 28.8 °C | 28.8 to 29.9 °C |
| Sampled Android thermal status | None | None |
| Mean CPU rail power during sample | 552 mW | 145 mW |
| Mean TPU rail power during sample | 119 mW | 312 mW |

## How to read these results

- Platform ran first using Audia’s local chunk and retry code with 24-second windows and 4 seconds of overlap. All returned confidence levels were unknown. Gap retries remained enabled. The temporary harness collected results before database merging.
- ML Kit genai-speech-recognition 1.0.0-beta1 ran in advanced streaming mode with word timing, paced at real time. Each 42-second interval included up to one extra second of audio on either side. Only timestamps inside the assigned interval counted. Timings exclude download and decoding. A faster untimed batch run was outside this test.
- The independent reference came from faster-whisper tiny.en running locally. Word disagreement is the edit distance divided by its 3,606 normalized words after lowercasing, removing punctuation and ignoring empty tokens. The reference can also make mistakes. These numbers measure agreement. A human transcript is needed to establish accuracy.
- Timing compares the middle word of 2,991 three-word sequences occurring exactly once in each of the three outputs. This excludes ambiguous repeated phrases. A long gap means at least 1.5 seconds with no new word after allowing 700 ms for the previous word, including the start and end of the recording. Short omissions can still occur.
- The phone was charging. [Perfetto power rails](https://perfetto.dev/docs/data-sources/battery-counters) sampled CPU and TPU energy over separate 90-second windows, one per run. These are whole-device component readings. They cannot isolate app battery consumption. Other playback and the sequential run order can affect power and temperature.

## Initial recommendation

The initial recommendation was to offer advanced streaming as an accuracy-first option. The v1.84 decision above supersedes that recommendation. Keep the current recognizer available for fast processing and fallback. Validate with a human-checked excerpt, Japanese audio and an episode with known missing speech before switching the default. Test transfer of the 42-second chunk boundaries and interrupted sessions before rollout.

## Hybrid timing experiment on Pixel 10 Pro

On December 12, 2026, an isolated test used the first 180 seconds of the cached English episode “Claude Obsidian Is INSANE!” Decoding used 16 kHz mono PCM. A temporary app ran ML Kit advanced one-shot without pacing, then the standard Android recognizer with Audia's chunk and retry settings. A local Python experiment aligned words and requested timed advanced streaming for uncertain spans with one second of context on each side. The test used no microphone input. The test app, temporary audio and test transcripts were removed. Production Audia was unchanged.

| Step | Time | Result |
|---|---:|---|
| Advanced one-shot | 78.36 s | 545 words, zero word timings |
| Fast | 35.70 s | 543 words, six shared timestamps |
| Strict retries | 61.85 s | 523 direct matches, 18 retry intervals |
| Selective retries | 13.98 s | 540 mapped words, four retry intervals |

Total recognition time was 175.91 seconds for strict alignment and 128.04 seconds for selective alignment. These sums exclude initial decoding, app launches, manual steps and host alignment. The 180-second comparison point is the duration of audio that streaming must accept at real-time pace. No separate wall-clock run of normal Quality was performed on this clip. The earlier 20-minute benchmark used different audio.

[The experimental aligner](../tools/hybrid_alignment.py) compares normalized English words in sequence. Fast timestamps were sorted and ties nudged forward by 1 ms. Strict alignment requests retries for all differences. Selective alignment reuses Fast timestamps for isolated word substitutions, drops isolated Fast extras and estimates timing for short compounds based on character lengths. Retries replace text in the uncertain interval, so the final wording can differ from one-shot. The selective result contained 544 words with increasing timestamps. Its largest interval between words was 1.4 seconds.

Against the same offline Whisper tiny.en reference of 544 words, Fast had 29 word edits, saved Quality streaming had 25, one-shot had 21, strict hybrid had 34 and selective hybrid had 21. The reference is automatic. These are disagreements, not measured errors. On 428 matching unique three-word phrases, the selective result's middle-word time differed from saved Quality by a median 308 ms and a 95th percentile of 688 ms. Against the independent reference, median and 95th percentile differences were 120 and 540 ms for selective hybrid, 244 and 508 ms for saved Quality. Neither source provides ground-truth timing.

Keep this experimental until real listening tests confirm highlight timing and retry boundaries. Japanese needs separate tokenization and evaluation. Google documents the [one-shot and streaming timing constraints](https://developers.google.com/ml-kit/genai/speech-recognition/android).
