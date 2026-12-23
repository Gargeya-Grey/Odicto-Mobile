## What's changed in 1.13.0

### Speaking

- **Your last word stays whole.** If you let go of the microphone while you are still finishing a word, Odicto keeps listening until the word ends, for about half a second at most.
- **You see when your words are in.** After typing, Odicto looks at the field and says "Text inserted" when your words are there. Otherwise Copy has them ready.
- **A short gap in the internet is fine.** With Gemini, Odicto keeps trying for up to 25 seconds after you finish (longer for a long recording). It says so, and you can cancel.
- **An interruption finishes your recording.** If the screen goes off, the time runs out or a system gesture gets in the way, Odicto writes down what you said so far.
- **Live keeps listening when you move the cursor.** The typing stops there, and Copy has every word.
- **AI needs no selection.** With nothing highlighted it works on the whole field. If you cancel, your cursor goes back to where it was.
- **Music pauses while you speak** and goes on when you are done.
- **The microphone tells you what it needs.** A tap shows how to speak. Odicto also tells you when the microphone is muted, a permission is missing or a key does not work.

### The keyboard

- **Your thumb no longer hides the choices.** Hold the comma, the full stop or the Search key on the small keyboard, and what they offer opens above your thumb.
- **Backspace takes a whole emoji**, and the open emoji panel has its own Backspace.
- **Capitals fit the field.** A name field gets one for each word. You can also hold Shift with one finger and type with another.
- **Marks sit close to the word.** A comma or full stop after a suggestion you picked takes the place of its space.
- **Fields that rearrange what you type**, such as card and phone numbers, leave your held key, caps lock, symbols and emoji panel as they are.
- **Apps no longer jump** when you leave a text field and tap it again quickly.
- **Clearer with TalkBack.** It says whether Shift is on or locked, and can type when you lift your finger.

### The app

- **Adding a key is guided.** Each key row shows three short steps and a link to the page where you make the key.
- **A new key is tested before it is saved.** Odicto asks the key's own provider whether the key works. If it does not, Odicto tells you there and saves nothing.
- **Home says what is missing.** With no key for the mode you use, Home says "Add your Gemini key" and takes you there. It no longer says "Ready to dictate" too early.
- **It opens straight onto Home**, in your own light or dark theme.
- **You can delete your dictations**, one at a time or all of them, in History.
- **One switch for the floating microphone** on Home. The Quick Settings tile always shows the same.
- **Save changes stays in sight** above the open keyboard. In a key field, the keyboard's Done key saves too.
- Fixed: the first tap on **Save changes** could do nothing while a text field was open.
- Fixed: two settings changed right after each other are both kept.

Existing release keys, settings, and history are preserved by an in-place update. Debug remains a separate app.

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
