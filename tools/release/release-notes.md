## What's changed in 1.11.1

- Groq is back. **Settings → Connections → Speech engine** chooses who writes your words in Raw and AI: Gemini (`gemini-transcribe-1`) or Groq (`whisper-large-v3`). Version 1.11.0 removed Groq by mistake.
- If your phone has a Groq key and no Gemini key, Odicto uses Groq without a change from you, as it did before 1.11.0. A Groq key that you did not remove is still saved. If it has both keys, it stays on Gemini until you choose Groq.
- With Groq, Raw text gets one formatting pass on Groq. It fixes punctuation and capitals only. If it fails, or changes a word or a number, you get the words as Whisper wrote them.
- Gemini stays the default for a new install. Live is unchanged.
- With **Hinglish output** on, the phone writes English words in English spelling for both engines. Groq may change punctuation and capitals only.
- **Settings → Updates → Check now** shows the **Download** button right there when a newer version exists, also for a version you hid with **Not now**.
- Existing release keys, settings, and history are preserved by an in-place update. Debug remains a separate app.

## Install

1. On your Android phone (Android 6.0 or newer), download the `.apk` file below.
2. Open it. If Android asks, allow your browser or file manager to install unknown apps.
3. Open Odicto and follow the setup: enable the Odicto keyboard and grant the microphone permission.
4. Add your own [Gemini API key](https://aistudio.google.com/apikey) in **Settings → Connections**. Raw, AI speech and Gemini Live all use it. An OpenRouter key is optional for AI answers and Text polish, and an OpenAI key is optional for OpenAI Live.

Existing release users can install this APK as an update and keep their settings, keys and history. Current debug builds install separately as **Odicto Debug**. Older self-built debug versions may have used the release package name; Android refuses an update signed with a different key. Do not uninstall an existing app without backing up anything you need, since uninstalling deletes its saved data.

Keys stay on your phone in Android Keystore. Voice requests go straight from the phone to the provider you pick. Odicto has no server and collects nothing. The one request it makes on its own is asking GitHub, at most once an hour when you open the app, whether a newer release exists, so it can show an update card; it sends nothing about you, and you can turn it off in **Settings → Updates**.

Optional: check the download against the `.sha256` file (`certutil -hashfile Odicto-*.apk SHA256` on Windows, `sha256sum` elsewhere).

## Feedback

Found a bug or have an idea? [Open an issue](https://github.com/Gargeya-Grey/Odicto-Mobile/issues/new/choose). Include your phone model and Android version.

This is a beta. Physical-device testing so far covers one Samsung Galaxy S24 Ultra.
