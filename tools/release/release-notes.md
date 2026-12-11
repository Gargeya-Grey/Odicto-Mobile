## What's changed in 1.11.0

- Raw and the speech step of AI now use Google's `gemini-transcribe-1`, and Gemini Live uses `gemini-transcribe-live-1`. One Gemini key runs all three. Odicto no longer uses Groq; if you saved a Groq key, **Settings → Connections** shows one row to remove it.
- Odicto uploads the recording while you speak, so text arrives sooner after you release. If Google is busy, it sends the same recording again without asking you. If Live cannot finish, it transcribes the audio it kept.
- With **Hinglish output** on, English words you speak keep their English spelling.
- Hold a key to type the symbol in its corner. Hold the comma for a full stop; you get another mark only when you slide to it. The strip closes when you lift your thumb.
- Hold the Done, Send or Search key in a field with more than one line to start a new line. Small dots on the key show when this is available.
- The bottom row of the keyboard has a new, calmer design.
- Code for a browser demo and a server that the app never used is gone. The download is about 0.4 MB larger, because the word lists for Hinglish output are now inside the app.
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
