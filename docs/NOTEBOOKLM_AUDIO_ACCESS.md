# NotebookLM Audio Overview access

## Result

With the installed Android client, the app can follow playback but has no supported way to fetch the currently playing audio automatically. The most reliable way to transcribe the entire recording without screen sharing is to import a copy of the original Audio Overview exported from the web. This is a proposed workflow. Version 1.58 supports live capture.

## Pixel 7a observations

- The native client (version code 180327) published a title, a 36-character ID, duration of 1,297,577 ms, playback timing, play, pause and seek. No audio URI appeared in the metadata or media description. Artwork referenced an Android resource. The session had no queue entries or extras. Rewind and fast forward were the only custom playback actions.
- A temporary Android client connected to the published MediaBrowser service. The current item lookup returned null, the root subscription returned zero items and there were no browser extras. The test client was removed.
- A read-only query of shared Android audio for the app owner or a duration within one second returned no matches. This test covers indexed shared audio only. A FileProvider declaration alone does not grant access to a file.
- In the production app, live audio reached on-device speech recognition and recognized words were saved. This route requires Android capture consent. No playback session was stopped for the research.

These results apply to the tested version and Audio Overview. The Android media ID is useful for local association. No test established that it is stable across devices or is a web artifact ID. The Android share payload was not tested.

## Available routes

| Route | Assessment |
|---|---|
| Android media controls | Use for playback, timing and identity. The [metadata contract](https://developer.android.com/reference/android/media/MediaMetadata) distinguishes a service-specific media ID from a URI. |
| Offline download in the native app | [Google's Android help](https://support.google.com/gemininotebook/answer/16296687?co=GENIE.Platform%3DAndroid&hl=en-GB) says offline Audio Overviews cannot be downloaded as device files. |
| Web download | [Google's Audio Overview guide](https://support.google.com/gemininotebook/answer/16212820?hl=en) describes downloading and sharing the audio. A sharing link grants access under notebook permissions and is not documented as a raw file URL. Some publisher restrictions apply. |
| Official API | The [public REST reference](https://developers.google.com/notebook/reference/rest) covers notebooks and sources. It has no generated Audio Overview download method. The [business API](https://docs.cloud.google.com/gemini/enterprise/notebooklm-enterprise/docs/api-audio-overview) covers creating and deleting overviews in business notebooks. Neither documents an Android media ID lookup. |
| Unofficial automation | [notebooklm-py](https://github.com/teng-lin/notebooklm-py) documents audio download through undocumented APIs. A separate trusted desktop integration would require account access and ongoing maintenance. Automatic matching to Android media IDs remains unverified. |
| Live capture | [Android playback capture](https://developer.android.com/media/platform/av-capture) requires user consent. Keep available for audio that cannot be exported. |

## Proposed import flow

1. Offer **Import audio** alongside live capture for NotebookLM. Accept a user-selected file through the [system file picker](https://developer.android.com/training/data-storage/shared/documents-files) or a shared audio stream through [Android Sharesheet](https://developer.android.com/training/sharing/receive). A text link alone does not supply the bytes.
2. Show the detected title and duration. Compare the decoded duration against the media session and ask the user to confirm the match, especially when the duration differs. Do not assume two generated versions of the same topic align.
3. Copy the selected stream to app cache and reuse LocalTranscriber's file processing stage. Keep existing live text until the imported transcript is successfully saved as a separate version. Delete the temporary audio afterward.
4. Associate the result with the current NotebookLM media ID and duration. Keep native playback, seeking, synchronization and saved language. On subsequent listens no capture or repeat import should be necessary.

For many overviews, a user-selected folder of already exported files could reduce repeat selections. Android does not allow granting tree access to the Downloads root. Use a dedicated subfolder and avoid broad storage permissions.

## Android and web identity experiment

Two independent reads of the active Android media ID agreed with the saved transcript for the tested Audio Overview. Its duration was 1,297,577 ms. The notebook URL provided for this test only contained a notebook ID. That ID differed from the Android media ID. This does not establish whether the audio artifact ID matches.

In [notebooklm-py 0.8.7](https://github.com/teng-lin/notebooklm-py/blob/f72b808af26004b34bf2e350470bdb48450c4535/src/notebooklm/_notebooks.py#L40-L54), an artifact share URL adds an artifactId query parameter to the notebook URL. The [web download implementation](https://github.com/teng-lin/notebooklm-py/blob/f72b808af26004b34bf2e350470bdb48450c4535/src/notebooklm/_web/artifact/downloads.py#L164-L197) looks up the artifact list within the notebook and extracts the audio URL. A matching Android ID would still require a notebook association and authorized access to the audio.

The tools directory contains an isolated Android probe and an offline comparison tool. Run from the project root with the Android SDK, Gradle and ADB configured.

```sh
probe=$(mktemp)
tools/notebook-probe/check.sh > "$probe"
python3 tools/notebook_audio.py --probe "$probe"
```

The probe reads the current media ID through Android MediaBrowser and outputs a SHA-256 digest and duration. It uninstalls its own test package. The comparison reads the link from standard input and defaults to offline mode. The optional --online mode requires a user-authorized notebooklm-py profile and restricts the lookup to the specified notebook. The optional --output flag downloads only a unique matching audio artifact and checks duration with ffprobe before saving a new file. No web credentials belong in the Android project.

Run the offline tests with Python 3.12 and ffprobe using `python3 -m unittest discover -s tools`. They use synthetic audio and a mock client.
