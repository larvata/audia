# Audia

Audia is an Android app that shows a synchronized transcript of the audio playing on your phone. It is built for language practice: tap a sentence to hear it again, or hold it for a translation and grammar notes.

## Features

- **Synchronized transcripts** for AntennaPod, YouTube, NotebookLM Audio Overviews and X Spaces in Chrome.
- **Tap to replay** a sentence when the player supports seeking.
- **On-device transcription** in English, Japanese and Chinese (Taiwan), using Android's speech recognizer.
- **Optional Gemini transcription** for podcast episodes, using your own API key.
- **Sentence study** with on-device Gemini Nano: translations, plain-English rewrites and grammar explanations.
- **Japanese readings** shown as furigana.
- **Sound scan** that labels music, laughter, applause and other sounds in an episode.
- **Saved transcripts** that fill in as you listen, with export to ChatGPT.

## Requirements

To run the app:

- Android 14 or later
- An on-device speech recognition service
- A device that supports Gemini Nano, for sentence study only

To build it:

- Android SDK with platform 36 and build tools 36.1.0
- JDK 17 or later
- Gradle 9.1 or later. The repository has no Gradle wrapper.

## Build and install

```sh
./build.sh
```

This builds a debug version, signs it with a local debug key and writes `audia.apk` to the project root. The key is created at `~/.android/audia-debug.jks` on the first build.

| Variable | Purpose |
|---|---|
| `ANDROID_SDK_ROOT` or `ANDROID_HOME` | SDK location. Defaults to `~/Library/Android/sdk`. |
| `ANDROID_BUILD_TOOLS_VERSION` | Build tools version. Defaults to `36.1.0`. |
| `GRADLE_BIN` | Gradle command. Defaults to `gradle`. |
| `TRANSCRIPT_DEBUG_KEYSTORE` | Path to a different debug keystore. |

Install the result on a connected device:

```sh
adb install -r audia.apk
```

`install.sh` also launches the app, but it only targets a Pixel 10 Pro.

## Use

1. Start playback in a supported player.
2. Open Audia and tap **Transcribe**.
3. Tap a sentence to replay it, or hold it for translation and grammar.

The screen stays on while Audia is open and transcribing. To change this, use **Keep screen on while transcribing** in the menu.

Audia needs notification access to detect players other than AntennaPod. Live transcription also needs audio permission and Android's screen-sharing consent. Turn off **Skip Silence** in AntennaPod so the transcript stays aligned.

## Privacy

Transcripts are stored on the phone. Local transcription and sentence study run on the device. Audia uses the network or shares data in these cases:

- Downloading podcast audio and artwork
- Looking up the public title of an X Space
- Downloading Gemini Nano, when you ask for it
- Uploading episode audio to Google, when you choose **Transcribe with Gemini**
- Sending a transcript to the ChatGPT app, when you share one

Your Gemini API key is encrypted with the Android Keystore.

## Tests

```sh
gradle testDebugUnitTest
python3 -m unittest discover -s tools
node tools/test_mecari.cjs
```

The Python tests need Python 3.12 or later and `ffprobe`.

## Project layout

| Path | Contents |
|---|---|
| `src/main` | App source, resources and bundled models |
| `src/test` | Unit tests |
| `tools` | Experiments, asset checks and the NotebookLM probe |
| `docs` | Design notes, research and feature ideas |
| `design` | Interface images and archived designs |

## License

Audia is licensed under the [Apache License 2.0](LICENSE).

The bundled Mecari and YAMNet files are also under Apache 2.0. See the [Mecari notice](src/main/assets/mecari/NOTICE.txt) and [YAMNet notice](src/main/assets/yamnet-NOTICE.txt) for their sources.

Audia is an independent project and is not affiliated with the players or services it works with.
