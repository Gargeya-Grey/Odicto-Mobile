## What's changed in 1.12.0

- Settings is now a short list: Speech, API keys, AI answers, Text polish, Live transcription, Keyboard, Theme and updates, Android setup. Each row shows its current setting in one line, and a row that needs you (a missing key, a setup step, an update) shows it there.
- A topic opens as its own page. The phone's Back button returns to the list.
- A key row is one line with **Add** or **Change**. The key field shows only after you tap it.
- Long explanations moved behind the **i** button of each row. No setting was removed, and no setting changed its value.
- **Speech engine** (Gemini or Groq) is now in **Settings → Speech**. The keys are in **Settings → API keys**.
- Existing release keys, settings, and history are preserved by an in-place update. Debug remains a separate app.

## Install

1. On your Android phone (Android 6.0 or newer), download the `.apk` file below.
2. Open it. If Android asks, allow your browser or file manager to install unknown apps.
3. Open Odicto and follow the setup: enable the Odicto keyboard and grant the microphone permission.
4. Add your own [Gemini API key](https://aistudio.google.com/apikey) in **Settings → API keys**. Raw, AI speech and Gemini Live all use it. A Groq key is optional, for Groq as the speech engine. An OpenRouter key is optional for AI answers and Text polish, and an OpenAI key is optional for OpenAI Live.

Existing release users can install this APK as an update and keep their settings, keys and history. Current debug builds install separately as **Odicto Debug**. Older self-built debug versions may have used the release package name; Android refuses an update signed with a different key. Do not uninstall an existing app without backing up anything you need, since uninstalling deletes its saved data.

Keys stay on your phone in Android Keystore. Voice requests go straight from the phone to the provider you pick. Odicto has no server and collects nothing. The one request it makes on its own is asking GitHub, at most once an hour when you open the app, whether a newer release exists, so it can show an update card; it sends nothing about you, and you can turn it off in **Settings → Theme and updates**.

Optional: check the download against the `.sha256` file (`certutil -hashfile Odicto-*.apk SHA256` on Windows, `sha256sum` elsewhere).

## Feedback

Found a bug or have an idea? [Open an issue](https://github.com/Gargeya-Grey/Odicto-Mobile/issues/new/choose). Include your phone model and Android version.

This is a beta. Physical-device testing so far covers one Samsung Galaxy S24 Ultra.
