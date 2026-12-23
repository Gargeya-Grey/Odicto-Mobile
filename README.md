# Odicto Mobile

Odicto is an Android voice input app with a native keyboard microphone, an optional floating control, and React/Capacitor settings. Voice requests go directly from the phone to the selected provider using keys stored with Android Keystore. Odicto has no server: no computer and no backend takes part in dictation.

- **Raw:** `gemini-transcribe-1`, Google's speech model, transcribes your speech with punctuation, capitals and numbers already in place and with fillers removed. Odicto compresses the recording on the phone and uploads it while you are still speaking, so only the last fraction of a second is left to send when you release. If Google is busy (HTTP 503), Odicto sends the same recording again, up to 4 more times. A fixed clean-up on the phone then replaces long dashes and curly quotes, so the text reads as typed.
- **AI:** `gemini-transcribe-1` transcribes the instruction, then Gemini or OpenRouter answers or edits explicitly selected text.
- **Speech engine:** you choose who writes your words in Raw and AI: Gemini (the default) or Groq (`whisper-large-v3`, with one Groq request that formats Raw text). Each uses its own key.
- **Live:** Gemini Live (`gemini-transcribe-live-1`) streams words into the original editor without pasting a second copy at completion. If the connection drops, Odicto reconnects and replays the audio it kept in memory, and if Live cannot finish or its final words are late, it transcribes that audio with `gemini-transcribe-1`.

Odicto follows your phone's light or dark setting. The **Light / Dark** button in the header switches the app, the keyboard and the floating microphone together; **Settings → Theme and updates → System** goes back to following the phone.

Settings includes touch feedback, an optional text preview, provider configuration, and local history. The floating control hides while the Odicto keyboard is visible. Settings and native controls support portrait and landscape layouts.

## Download and try it

1. On your Android phone (Android 6.0 or newer), open the [latest release](https://github.com/Gargeya-Grey/Odicto-Mobile/releases) and download the `Odicto-v*.apk` file.
2. Open the file and allow the install when Android asks.
3. Open Odicto, enable the Odicto keyboard, and grant the microphone permission.
4. Add your own [Gemini API key](https://aistudio.google.com/apikey) in **Settings → API keys**. Raw, AI speech and Gemini Live all use it. To use Groq for Raw and AI speech, add a [Groq API key](https://console.groq.com/keys) there and choose **Groq** in **Settings → Speech**.

**Staying up to date.** When you open Odicto it checks, at most once an hour, whether a newer release exists and shows an **Odicto X is available** card on Home. Tap **Download**, open the file when it finishes, and Android updates Odicto in place; your keys and history stay. This is the only request Odicto makes on its own, and it sends nothing about you. Turn it off in **Settings → Theme and updates**.

Already have a build you installed from Android Studio or USB? Android will refuse this APK because the signing key differs. Uninstalling the old build first deletes its saved keys, settings and history, so note your keys before you do it.

Odicto is in beta. Please [report bugs and send feedback](https://github.com/Gargeya-Grey/Odicto-Mobile/issues/new/choose) with your phone model and Android version. To contribute code, read [CONTRIBUTING.md](CONTRIBUTING.md).

## Stack

- `apps/mobile/android`: Kotlin keyboard (IME), floating control, recording, provider requests and insertion
- `apps/mobile/src`: React, Vite and Capacitor screens for onboarding, settings and history

## Development

Requirements: Node.js 22+, npm, and Android Studio with JDK 21 and Android SDK 35 for native work.

```bash
npm ci --include=dev --include=optional
npm run verify
```

Android:

```bash
npm run build
npm run android:sync
npm run android:open
```

From `apps/mobile/android`, run `gradlew.bat testDebugUnitTest assembleDebug` on Windows, or `./gradlew testDebugUnitTest assembleDebug` elsewhere, with JDK 21 and SDK 35 configured. Install `app/build/outputs/apk/debug/app-debug.apk` on the phone, enter provider keys in Settings → API keys, and complete Android setup to enable the keyboard and permissions. USB is only needed for installation and debugging.

Keep the root `package-lock.json` as the single npm lockfile. Local environment files, signing keys, generated builds, and diagnostic screenshots are excluded from Git. Device testing details and known validation limits are recorded in [Android development](docs/android-development.md) and [S24 Ultra checks](docs/s24-ultra-testing.md).

## Product limits

The single `app.odicto.mobile` build inserts text through the Odicto keyboard only. It declares no accessibility service, so Google Play Protect does not block installing it from GitHub. The floating microphone therefore dictates while Odicto is the active keyboard (and says why when it is not). Password, phone, numeric/payment-like, and protected fields block voice actions. Insertion revalidates the original editor; changed focus rejects delivery and keeps explicit Copy recovery, with device-only history when persistence succeeds. Audio is request-scoped and never saved. Only a failed dictation keeps its recording, in memory for at most 10 minutes, so **Retry** can send it again. Overlay permission is optional, and the keyboard microphone is the fallback. OEM overlay behavior requires physical-device verification.

Older `app.odicto.mobile.legacy` installations have separate local data. Installing the unified APK does not migrate their history, settings, clipboard items, or Keystore keys. Do not uninstall or clear an old installation without explicit data-loss approval. Generated flavor APKs left in build directories are obsolete outputs, not supported alternatives.

iOS, accounts and billing are not built. Tablet viewport checks do not establish physical-tablet microphone or IME reliability.

See `docs/architecture.md`, `docs/android-development.md`, and `docs/privacy-and-security.md`.

## License

[Apache License 2.0](LICENSE). Keep the [LICENSE](LICENSE) and the [NOTICE](NOTICE) file, which credits Gargeya Sharma as the author, with any copy or derivative work you distribute.
