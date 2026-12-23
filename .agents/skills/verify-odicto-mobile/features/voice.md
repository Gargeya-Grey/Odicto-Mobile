# Voice dictation

Raw, AI, and Live use the keyboard microphone; the floating microphone is optional when overlay access is available.

## Sub-features

- `voice-raw` transcribes speech with `gemini-transcribe-1` using the saved Gemini key, streaming the recording while the user speaks. There is no formatting request.
- `voice-raw-groq` (Speech engine: Groq) sends the recording once after release to Groq `whisper-large-v3` with the saved Groq key, then formats the words once on Groq; any formatting problem keeps the Whisper words.
- `voice-ai` uses the selected answer provider after transcription.
- `voice-live` uses Gemini Live (`gemini-transcribe-live-1`). A dropped socket reconnects and replays the in-memory session audio; if Live cannot finish, or its final words are late, the audio goes once to `gemini-transcribe-1` and the first transcript is inserted.
- `voice-overlay` offers dictation while Odicto remains the active keyboard.
- `voice-overlay-lock-listening` draws a voice-level halo that expands slightly beyond the stationary floating lock disc during unlocked recording.
- `voice-language-hint` passes the saved input language as a BCP-47 `languageCodes` value to Raw, AI speech and Gemini Live; Automatic sends none, and a language Google does not list is detected automatically.
- `voice-vocabulary` passes saved vocabulary tags as `customVocabulary` to `gemini-transcribe-1` (Raw and AI) and to Gemini Live.
- `voice-hinglish` with Hinglish output on writes spoken English words in English spelling and Hindi words in Latin script, on the device.
- `voice-openai-live` streams through the explicitly chosen OpenAI Live model and key, with the same guarded composing/insertion lifecycle.
- `voice-nothing-lost`: a recording is thrown away only by a cancel button or by moving into a protected field. The power button (with the floating microphone on), a system gesture during a hold, a second finger and the time limit finish it instead.
- `voice-no-connection`: with Gemini speech, a finished recording is tried again for up to 25 s (55 s for a long one), with a status line and a working Cancel, before it gives up. Groq speech says at once that there is no connection.
- `voice-retry`: a failed recording can be sent again for 10 minutes with the Retry button (keyboard header, floating card and options), without speaking. Success, Cancel, a new recording and the 10 minutes erase it. After a Live dictation that had typed a part, the words go to Copy only.
- `voice-wrong-key`: a key that the provider refuses ends the dictation at once with a message that names the key and says to check it in Odicto, in Raw, AI and Live. Prove it only on an install with no real key saved.
- `voice-live-cursor`: when the cursor or the field changes during Live, typing stops and the recording goes on; Copy and History have every word.
- `voice-microphone-truth`: a muted or occupied microphone is named while the user speaks, a slow connection only while it lasts, and a missing permission says where to give it. One line shows the most important thing that still holds: muted, then the time left, then the connection.
- `voice-delivery-truth`: "Text inserted" only when the field showed the words. Otherwise the line says to check the field and that Copy has them. Cancel after the words are written changes nothing; they are reported and kept.
- `voice-cancel-compact`: in the narrow row, where there is no Cancel button, a tap on the microphone cancels while the words are on their way.
- `voice-music`: music pauses while the microphone listens and goes on when it closes.
- `voice-last-word`: the microphone stays open for up to 360 ms longer than its fixed 120 ms while the last word still sounds, in every mode and from both microphones.

## How to get to it (user POV)

Complete Home setup, select Odicto in a synthetic editor, choose a mode, and hold and release the microphone. Enable the floating microphone only for its separate journey.

## Driving it with ADB and the visible app

Preconditions: a dedicated unlocked target, microphone permission, an eligible synthetic field, and the relevant keys entered privately. Real provider requests may consume quota.

- Use Raw to dictate a short synthetic phrase. Observe the final field or the app's explicit unverified/recovery state. Google answers HTTP 503 some of the time; the app repeats the request up to 4 times with a short status line, so a single 503 is not a failure. A Raw failure after all 5 requests, or a 400, 401, 403, 404 or 429, is a failure to record. Raw ends inside 25 s (up to 55 s for a long recording on a slow link); a longer wait is a failure to record.
- With Hinglish output on, dictate a synthetic phrase that mixes Hindi and English words (for example a Hindi sentence with the English words "meeting" and "email"). Check that the English words appear in English spelling and the Hindi words in Latin script, and that a plain Hindi sentence has no English word in it. Record a wrong word exactly: an English word left in Hindi spelling belongs in `hinglish/loanwords.tsv`, and a Hindi word that came out as English belongs in `hinglish/hindi-words.txt`.
- Do not read, copy or print a saved key value as evidence. Name only whether a key row shows Saved.
- Choose AI and provide a spoken instruction on synthetic selected text; verify the displayed result and destination. Repeat with each configured answer provider when keys are available. A busy answer provider (HTTP 500, 502, 503 or 504) is asked again up to 2 times with a short status line. When the provider sends nothing for 30 s, or the answer is not complete in 40 s, the app says the provider did not answer in time and keeps the transcript for Copy; record the answer model with that result, because the app does not substitute another model.
- Choose Live and dictate a short synthetic phrase. Check visible output and cancellation separately. Time the wait from release to the finished text: about half a second is normal, and a wait of several seconds with the words already on screen means Google sent no final and the backup request finished the session. Record that wait; it is not a failure unless the text is wrong or doubled.
- If overlay permission is available, repeat from the floating microphone with the Odicto keyboard active, and verify the keyboard microphone remains available.
- Hold the floating microphone in each voice mode. Once recording begins, keep the thumb over the microphone and verify the visible lock target has a quiet steady halo during silence and expands/brightens with speech, extending slightly outside the disc without clipping. Slide onto the lock and verify it disappears while the existing microphone feedback continues. Repeat release, cancel, connection failure, and a new recording; no lock halo should remain outside unlocked recording. Check light/dark themes and disabled system animations (a steady halo), and confirm the keyboard lock and all hit targets are unchanged.
- Set Spoken language to Hindi in Settings > Speech. In Raw, dictate a synthetic Hindi phrase, then repeat in AI with a synthetic instruction. Switch to Automatic and repeat with mixed Hindi/English speech. Record the actual transcripts separately from request-wiring tests; the hint does not guarantee script or code-switching accuracy. Verify Live still works independently of this setting.
- Save a synthetic product name in Vocabulary hints and repeat Raw/AI dictation, observing actual spelling separately from request-wiring tests. Verify removing all hints still permits dictation.
- Release while the last word of a synthetic phrase is still sounding and check that the word is whole. Repeat with background noise. Then pause for a second before the release and check that the wait is not longer. Cancel during a word: nothing is inserted.
- Lock the recording hands-free with the floating microphone on, speak, and press the power button. Unlock: the words are in the field or in History, never gone. Then hold the microphone and touch it with a second finger: the recording goes on until the first finger lifts. Speak hands-free for longer than the phone's screen timeout: the screen stays on.
- Turn on airplane mode, dictate a short synthetic phrase in Raw and release. The line says "No connection. Trying again…". Turn airplane mode off within 20 s: the words arrive. Repeat without turning it off: after about 25 s the line says that there is no internet connection. Then turn airplane mode off and tap Retry: the same words arrive and the microphone stays closed (no green dot). Repeat and cancel during the wait. Put airplane mode back as it was.
- Play music on the phone's speaker, hold the microphone and speak: the music pauses, and goes on when the finger lifts, before the words arrive. Cancel gives it back too. Then switch off microphone access in Android's quick settings, start hands-free and wait two seconds: the line says "No sound. The microphone may be muted or in use." Switch it on again: the line goes away. Put the switch back as it was.
- For OpenAI Live, privately save a suitable key and select each offered model in turn. Dictate into an isolated host from both keyboard and overlay. Verify partial text, release/finalization without duplicate insertion, cancel, quick release, focus/selection changes, missing/removed key, network failure, and timeout with already typed words retained. Confirm no automatic provider retry. Compare Gemini Live after switching back. Missing credentials or physical hardware remain NOT CHECKED.
- Lock the microphone and continue speaking through rapid partial updates with each Live model. Verify that delayed editor readback does not interrupt recording, and that a genuine cursor move or field switch stops the typing with "Typing stopped, your words are kept" while the recording goes on. Speak one more sentence and release: the field keeps what was typed, and Copy and History have all of it. Repeat release during a burst; the final result must not overtake a pending partial update or duplicate text.

## Gotchas

- Keep protected fields and personal conversations out of test captures.
- A physical microphone, actual host insertion, and live provider service require their own evidence; emulator or mock results do not prove them.
