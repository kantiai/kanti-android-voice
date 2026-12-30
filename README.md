# Kanti Voice for Android

A free, open source English voice for Android. It speaks on the phone, with no connection.

- **Open a PDF or book.** Listen offline to a local PDF, EPUB, TXT, HTML or Markdown file. You can also use Share or Open with from another app.
- **A voice for every app.** Choose Kanti in Android's text-to-speech settings. Reader apps, maps and TalkBack then speak with it.
- **Read a selection.** Select English text and choose *Read with Kanti* in apps that offer it. Kanti starts reading right away, even if the selection is a link. Stop or Back returns you to the original text.
- **Share a note.** Hear the words first. Tap *Open linked page* to choose a link. A web address on its own or on a separate line below a short title opens as a page. Tap *Read shared text* to hear the original words instead.
- **Read a page aloud.** In your browser, tap Share, then *Read aloud with Kanti*. It finds the article, marks the sentence you hear and keeps reading with the screen off. Pause and skip on the lock screen.

No account, no ads, no tracking. The app needs Android 8.0 or newer.

![Kanti Voice, the reader and lock screen controls](store/screens.png)

## Use it

1. Install it from [Google Play](https://play.google.com/store/apps/details?id=com.kantiai.voice). Or download `KantiVoice-1.1.1.apk` from [Releases](https://github.com/kantiai/kanti-android-voice/releases/latest). Then open it.
2. Tap **Open a PDF or book** and choose a file. Kanti starts reading at your last sentence. Tap a sentence to jump. Tap the title to choose a page or chapter, or the moon for a sleep timer. **Continue reading** returns to the last book even after you share a web page.
3. In a browser, tap **Share** and choose **Read aloud with Kanti**. Kanti needs a connection to open the article. The speech runs on your phone.
4. To use Kanti as your phone’s voice, tap **Open voice settings**, then **Preferred engine**, then **Kanti Voice**.

## Build it

You need JDK 17, the Android SDK (platform 36), NDK 27.1.12297006 and CMake 3.22.1.

```sh
./gradlew :app:assembleRelease      # app/build/outputs/apk/release/app-release.apk
./gradlew :app:bundleRelease        # the bundle for Google Play
```

The release build is unsigned unless `keystore.properties` is present. To sign with your own key, add a `keystore.properties` file next to this one with `storeFile`, `storePassword`, `keyAlias` and `keyPassword`. Git ignores it.

The public key for voice updates is in `app/src/main/assets/voice.der`. The bundled voice works offline. Never put the signing key in the app.

## Test it

```sh
./gradlew :app:testDebugUnitTest            # text and page rules, on your computer
./gradlew :app:connectedDebugAndroidTest    # everything, on a phone or emulator
```

The phone tests make 50 sentences with Tiny and compare every sample with the reference. They speak through Android's own `TextToSpeech`, stop sentences in the middle, and make every line of a 5,000 word story.

## How it works

| Part | What it does |
|---|---|
| `app/src/main/cpp/engine` | Kanti Tiny in plain C, from [kanti-tts](https://github.com/kantiai/kanti-tts). |
| `app/src/main/cpp/kanti_jni.c` | The bridge to Kotlin. The engine keeps its memory in place, so one sentence is made at a time. |
| `text/Sentences.kt`, `Spoken.kt`, `Script.kt` | Split long text into sentences, turn dates, money and units into words, and set the pauses. |
| `BookFiles.kt`, `Books.kt` | Read a content grant into private storage, match previous positions and prepare a few sections at a time. |
| `Epub.kt`, `BookText.kt` | Follow EPUB spine and chapter targets. Stream text without executing scripts or loading links. |
| `Pdf.kt`, `PdfLayout.kt` | Read glyph positions with PdfBox-Android and order text by column. |
| `Player.kt` | Makes the next lines while the current one plays, so there is no wait between sentences. |
| `VoiceIndex.kt`, `VoiceStore.kt`, `VoiceUpdates.kt` | Check a signed voice index at most once a day in the app, ask before downloading a new voice, try it separately and keep the previous one for rollback. |
| `VoiceService.kt` | Kanti as a voice of the phone. |
| `Page.kt`, `Reader.kt`, `ReadingService.kt` | Load one shared page, keep its article, and read it with the screen off. |

## What it cannot do

- English only. Language detection can miss short or mixed passages.
- Scans without text and password-protected PDFs need another tool. Unusual columns, tables, mathematical notation and custom fonts may read out of order.
- Files must fit in 96 MiB. EPUB entries are limited to 16 MiB each and 256 MiB in total. Text and HTML work best in UTF-8.
- It cannot read a page that needs a sign-in or that builds its text with scripts. Select the text and share that.
- Some names and rare words come out wrong. Please open an issue with the sentence.

## Privacy

See [PRIVACY.md](PRIVACY.md). Pages you open and voice updates use the internet. Kanti checks for voice updates at most once a day when you open the app, never from the system voice service, and downloads a new voice only when you tap Update. Speech stays on your phone.

## Licence

Apache-2.0. The pronunciation dictionary comes from CMUdict and its [licence](CMUDICT-LICENSE) must travel with every copy. See [NOTICE](NOTICE) for the rest.
