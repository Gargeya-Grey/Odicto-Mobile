# Settings and providers

Settings opens as a list of eight topics, each with one line that states its current setting. A topic opens as its own page. The Settings screen lets a user choose and save separate providers for AI Answers and Text Polish.

## Sub-features

- `settings-list` shows the topics Speech, API keys, AI answers, Text polish and Live transcription under Voice, and Keyboard, Theme and updates and Android setup under Phone. Each row has a one-line summary; a row that needs the user (a missing key, a setup step to do, an update) shows its line in the warning colour.
- `settings-back`: Android Back goes topic, then list, then Home. A tab tap inside a topic leaves the topic, and Back from that tab goes Home, not into the topic again.
- `key-rows`: a key row is one line with `Add` or `Change`. The password field shows only after that tap, with three numbered steps and a link to the provider's key page above it, and `Remove saved key` and `Cancel` under it. `Remove saved key` asks first, in the same place.
- `save-bar`: unsaved edits show `Save changes` and `Discard` on every page, Home and History included. With the phone's keyboard open, the bar stands above the keys and the focused field stays in sight above the bar.
- `key-test`: `Save changes` with a new key asks the provider about it first. A refused key is not saved and shows `This key does not work. Copy the whole key and paste it again.` under its field. A key that the provider did not confirm is saved, and the notice says so. The keyboard's own Done key in a key field does the same as `Save changes`.
- `home-next-step`: the status line on Home names the first open step of the setup list under it: microphone, keyboard on, keyboard picked, key.
- `home-missing-key`: Home names the key that the active mode needs, with an `Add` button that opens API keys, and does not say `Ready to dictate` until it is saved.
- `settings-kept`: a change made by the keyboard, the floating microphone or the tile stays when the app saves another setting at the same moment, and shows on the open page at once.
- `page-recovery`: when the page's own process ends, the app opens the page again and the keyboard lives on.
- `providers-independent` keeps the two choices independent.
- `providers-persist` restores the saved choice and model when Settings reopens.
- `providers-legacy` retains an existing OpenRouter Polish configuration after an authorized upgrade.
- `spoken-language` saves one input language for Raw, AI speech and Gemini Live, with Automatic as the default.
- `vocabulary-tags` adds/removes explicitly saved spelling hints sent to the Gemini speech models, including unfinished input at Save.
- `live-provider` keeps Gemini/OpenAI Live provider and model choices separate; OpenAI becomes available after saving its key.
- `live-model-picker` shows `Gemini Transcribe Live 1` (`gemini-transcribe-live-1`), the only Gemini Live model, in the shared searchable listbox. A stored retired id `gemini-3.5-transcribe-live` reads as the new one, and so does every other stored Gemini Live id.
- `speech-engine` chooses Gemini or Groq for Raw and the speech step of AI, and saves at once. Until the user chooses, a phone with a Groq key and no Gemini key shows Groq; every other phone shows Gemini.
- `speech-keys`: the Gemini key and the Groq key each have a row. Settings names the key that the active mode and engine are missing.

## How to get to it (user POV)

Tap the `Settings` tab. Tap a topic row, such as `AI answers` or `Text polish`, in the Settings list. Inside a topic, `Settings` stands in the header in place of the wordmark and goes back to the list, to the row that was opened. On Home, the engine line opens the topic that changes it.

## Driving it with ADB and the visible app

Preconditions: the candidate is running on the isolated target in the main skill, with no key values shown in evidence.

- Open Settings and check the list: two groups, eight rows, a summary line on each, no scroll needed on a 6.8 inch phone at default font size. Open each topic, press Android Back and confirm the list returns; press Back again and confirm Home. Open a topic, tap the History tab, press Back and confirm Home. Open a topic and tap the Settings tab: the list returns.
- In AI answers, open the Model picker and leave it open, then tap the History tab: the picker closes and History shows; Back then shows Home. Open a topic and double-tap `Settings` in the header: the list shows, not Home. In Keyboard, type a synthetic word in Learned words without adding it, go back to the list and open Keyboard again: the typed word is still in the field. Clear the field afterwards.
- In API keys, confirm each row is one line (`Saved` chip, `Change` or `Add`). Tap `Add` on a key that is not saved: the password field opens and takes focus. Tap `Cancel`: the row folds and nothing is saved. Never type a real key for evidence, and never capture a screenshot while a key field holds text.
- Key test: type a made-up key such as `not-a-real-key` in a row with no saved key, and tap `Save changes` once while the field is focused. Confirm `Testing key…`, then the message under the field, and that the row shows no `Saved` chip after `Discard`. Repeat with no network: the key is saved and the notice says that it was not tested; remove that made-up key afterwards. Repeat with the keyboard's Done key instead of the tap: the same message, and the cursor is back in the field. Do this on the isolated target, never over a saved personal key.
- Check `save-bar` with the keyboard open: in Speech, type a synthetic word in Vocabulary hints. `Save changes` and `Discard` stand directly above the keyboard, folded and with the full keys, and stay there while the page scrolls; the clock stays readable. One tap on `Discard` works.
- Open a searchable model menu and tap outside it: the menu closes and nothing else happens. Open it again and scroll the page a little: it stays open.
- Open Text polish and choose Gemini in its Provider control. Inspect that its model control changes to a Gemini model. Choose `Save changes` and wait for `Saved`.
- Open a Gemini model menu. Check that bundled names appear immediately, then wait for Google's catalog or a clear failure. Reopen it to exercise a fresh lookup. A listed model is not proof that the project has access or quota.
- Return Home and reopen Settings. Verify Text polish still shows Gemini. Set AI answers to OpenRouter and save; reopen both sections and verify Polish still shows Gemini.
- Repeat with Text polish set to OpenRouter and AI answers set to Gemini. Inspect the saved choice after reopening.
- On a separate authorized upgrade fixture with a known existing OpenRouter Polish model, install the candidate over the old build and confirm its provider and model remain unchanged. Do not do this to a personal installation without authorization.
- In Settings > Speech, open Spoken language. Search for Hindi, choose it, and verify the immediate save. Return Home, reopen Settings, and restart the app to confirm persistence. Choose Automatic and confirm it persists too. Open the row's info button and check the text explains that this applies to Raw, AI and Gemini Live, recommends Automatic when switching languages, and says `A language your speech engine does not list is detected automatically.` Verify Back closes the menu and focus returns to its trigger.
- Check `page-recovery` on a debug build: note `pidof app.odicto.mobile.debug`, forward its developer socket (`adb forward tcp:9333 localabstract:webview_devtools_remote_<pid>`) and send the DevTools command `Page.crash` to the page. The launch picture shows, then Home, and `pidof` is unchanged. Send it again within 10 s: the screen closes, `pidof` is still unchanged. Press Home first, send it, and open the app after 15 s: Home shows as usual.
- In Settings > Speech, type `Odicto,New Delhi,` in Vocabulary hints. Check that two tags appear and spaces remain inside the second tag. Remove one with its named remove button. Paste a comma/newline list, then use Hindi IME composition and verify no premature split. Save a pending term without a final comma, reopen/restart, and confirm it became a saved tag. Verify Discard and Clear all followed by Save. An oversized list must show an error and retain rejected text. Check focus, TalkBack labels, wrapping, and remove targets in light/dark themes and at large font sizes.
- With no OpenAI key, verify Live offers Gemini and explains how to enable OpenAI. Enter a key privately and Save. Verify OpenAI appears, choose it and a model, Save, and reopen. Switch to Gemini and back; both model choices should remain. Remove the OpenAI key; an already selected OpenAI remains visible but disabled, and recording refuses with a clear missing-key notice instead of falling back.
- In Settings > Speech, confirm the first row is `Speech engine` with `Gemini` and `Groq`. In Settings > API keys, confirm a `Gemini key` row and a `Groq key` row. Choose Groq: with no Groq key saved, the Speech page must show a row `Raw needs your Groq key.` with `Add key`, which opens API keys; the Settings list must show the same line under API keys in the warning colour; and the Home engine line must read `Speech engine`, `Groq` in Raw. Choose Gemini again and confirm the line names the Gemini key or disappears. Reopen Settings to confirm the choice stays. Evidence names only whether a row shows Saved, never a key value.
- With Gemini selected under Live, open the model dropdown and search `Transcribe`. Select `Gemini Transcribe Live 1`, Save, and reopen to confirm persistence. It is the only Gemini Live model. On a phone that previously saved `gemini-3.5-transcribe-live`, confirm the picker shows `Gemini Transcribe Live 1` and no second Current model entry. Back closes the menu and returns focus. Any other stored Gemini Live id also shows as `Gemini Transcribe Live 1`. Search text does not create arbitrary model IDs. Verify OpenAI's model dropdown remains available after switching providers.

## Gotchas

- The list rows are single buttons: their accessible text is the title and the summary together, so match a row by the start of its text.
- A first UI dump after install can hold only the shell (7 nodes). Dump again after a few seconds.
- A UI selection before `Save changes` is an unsaved draft. Reopening is the persistence check.
- A mock bridge or browser preview cannot prove Android DataStore persistence.

- Vocabulary keyboard continuity: expand the keyboard in Vocabulary hints, type at least 20 characters, add a comma, and type another phrase. The grid must remain expanded through input-view refreshes. Move to a new editor and verify it starts collapsed. Record physical-device evidence separately from lifecycle unit tests.

- With Android autofill enabled (including NordPass), focus Vocabulary hints, type two letters and then at least 20 characters, add a comma to create a tag, and continue a second phrase. Verify no autofill popup takes focus or hides the keyboard. The settings WebView does not expose virtual credential fields to Android autofill services; API keys are managed explicitly by the app. Discard the synthetic draft afterward.
