## What's changed in 1.13.0

- **Your last word stays whole.** If you let go of the microphone while you are still finishing a word, Odicto keeps listening until the word ends, for about half a second at most.
- **Adding a key is guided.** Each key row shows three short steps and a link to the page where you make the key.
- **A new key is tested before it is saved.** Odicto asks the key's own provider whether the key works. If it does not, Odicto tells you there and saves nothing.
- **Home says what is missing.** With no key for the mode you use, Home says "Add your Gemini key" and takes you there. It no longer says "Ready to dictate" too early.
- Fixed: the first tap on **Save changes** could do nothing while a text field was open.
- Existing release keys, settings, and history are preserved by an in-place update. Debug remains a separate app.

## Install

1. On your Android phone (Android 6.0 or newer), download the `.apk` file below.
2. Open it. If Android asks, allow your browser or file manager to install unknown apps.
3. Open Odicto and follow the setup: enable the Odicto keyboard and grant the microphone permission.
4. Add your own [Gemini API key](https://aistudio.google.com/apikey) in **Settings → API keys**. Raw, AI speech and Gemini Live all use it. A Groq key is optional, for Groq as the speech engine. An OpenRouter key is optional for AI answers and Text polish, and an OpenAI key is optional for OpenAI Live.

Existing release users can install this APK as an update and keep their settings, keys and history. Current debug builds install separately as **Odicto Debug**. Older self-built debug versions may have used the release package name; Android refuses an update signed with a different key. Do not uninstall an existing app without backing up anything you need, since uninstalling deletes its saved data.

Keys stay on your phone in Android Keystore. Voice requests go straight from the phone to the provider you pick. When you save a new key, Odicto tests it once with that key's own provider. Odicto has no server and collects nothing. The one request it makes on its own is asking GitHub, at most once an hour when you open the app, whether a newer release exists, so it can show an update card; it sends nothing about you, and you can turn it off in **Settings → Theme and updates**.

Optional: check the download against the `.sha256` file (`certutil -hashfile Odicto-*.apk SHA256` on Windows, `sha256sum` elsewhere).

## Feedback

Found a bug or have an idea? [Open an issue](https://github.com/Gargeya-Grey/Odicto-Mobile/issues/new/choose). Include your phone model and Android version.

This is a beta. Physical-device testing so far covers one Samsung Galaxy S24 Ultra.
