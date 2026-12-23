# Odicto Mobile verification map

Read the entry matching the changed user journey. Every journey requires the device and candidate-build preconditions in [the skill](../SKILL.md). These recipes are unproven until run on a real target; missing preconditions are NOT CHECKED, not passes.

- [Settings and providers](settings-providers.md) covers the Settings list, its topic pages and Back, the one-line key rows, independent AI Answers and Text Polish choices, the speech engine choice (Gemini or Groq) and its keys, spoken language, vocabulary tags and keyboard continuity, Gemini/OpenAI Live selection, and persistence.
- [History](history.md) covers the list of dictations, its search, deleting one or all of them, and the two newest entries on Home.
- [Text Polish](text-polish.md) covers selected and whole-field correction, recovery, and provider failures.
- [Keyboard and protected fields](keyboard.md) covers visible typing, overlapping thumbs, letter holds for symbols (also in a slow app), the comma strip, the new line behind an action key, the bottom rail, automatic capitals and a held Shift, words picked on the strip, numeric and phone keypads, emoji, held Backspace, fields that start again while the user types, terminals, protected-field refusal, where a message is shown, and what a screen reader hears.
- [Voice dictation](voice.md) covers Raw (`gemini-transcribe-1`), AI, Live (`gemini-transcribe-live-1`) and Hinglish through the keyboard and optional floating microphone, including provider-busy repeats, locked recording, rapid partial updates, delayed editor readback, and the lock target's listening halo.
