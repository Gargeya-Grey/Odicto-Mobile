# Keyboard and protected fields

The Odicto keyboard starts in its voice-first layout, can expand for typing, and refuses sensitive actions in protected fields.

## Sub-features

- `keyboard-typing` inserts synthetic text in an eligible host field.
- `keyboard-order` keeps the order of overlapping thumbs: with Space still down, the next letter comes after the space.
- `keyboard-hold` holds a letter for 300ms: release types its corner symbol, a one-cell slide types the capital, sliding off keeps the letter. The 123 page shows the same symbol at the same position.
- `keyboard-hold-slow-app` keeps the held symbol when the app reports the cursor late (a web page with a slow input handler, X reply, a search box).
- `keyboard-comma` holds comma for 170ms: the full stop is under the finger wherever the finger rests on the key, and another mark needs a deliberate move.
- `keyboard-above-thumb` draws every hold strip and pressed-key preview above the key, also over the header for the collapsed keyboard and the number row.
- `keyboard-newline` holds an action key (Done, Send, Go) for 300ms in a field of several lines: release types a new line, a slide to the action cell does the action. The action fires on release there.
- `keyboard-rail` is the bottom row: emoji and clipboard in the left corner, the keyboard switch in the right corner (with Backspace beside it while the emoji are open), nothing under the space bar.
- `keyboard-capital` shows capital keys and a filled Shift arrow before a sentence-start letter; one Shift tap refuses it. Email, address and no-suggestions identifier fields show small letters. A name field gets one per word, a code field keeps them on, and a swiped word gets the one a typed word would get.
- `keyboard-shift-hold` keeps capitals while one finger rests on Shift and another types, also at a sentence start. Lifting Shift ends them.
- `keyboard-picked-word` fits what follows to the space of a word picked on the strip: a comma or full stop takes that space's place, a Space out of habit adds nothing, and a second one ends the sentence.
- `keyboard-action` shows an app's own label on the action key and sends the app's own code.
- `keyboard-emoji` inserts repeated emoji without closing the panel. While the emoji cover the keys, a Backspace sits beside the keyboard switch: a tap takes one, a hold goes on. Every tap in the panel can be felt.
- `keyboard-refresh` keeps what the user holds and looks at when an app writes its own text into the field after every key (a card or phone number, a styled message): caps lock, the 123 page, an open emoji panel, a held Backspace, a held letter. A sent message returns to the letters. A held Backspace never goes on in another field, and it stops when nothing proves the field: a number, phone or password field of a web page that starts again.
- `keyboard-reposition` lets the first Backspace count after a tap into a word that was just typed.
- `keyboard-backspace` takes a whole emoji per press (a family, a flag, a skin tone, a keycap) and one sign of a written letter; a hold also empties a password or a private (incognito) field.
- `keyboard-height` tells the app how much of the screen the keyboard takes: the header alone when it opens, also when a field closes and opens again within a second.
- `keyboard-terminal` sends Backspace and Enter as keys to a terminal or a remote screen.
- `keyboard-message` explains a refusal over the keys or over the open panel; with the keys folded away the header's status line says it.
- `keyboard-screen-reader` says "Off", "On" or "Caps lock" after Shift, and marks every key as a key, so TalkBack can type when the finger lifts.
- `keyboard-protected` refuses voice, emoji, and clipboard in protected fields while allowing ordinary typing where supported.
- `keyboard-numpad` opens numeric and phone fields directly to large keys. Integers show digits; signed and decimal fields add their requested symbols; phone fields add +, * and #. Backspace and the editor action remain available. The collapse toggle is disabled while the keypad is required.

## How to get to it (user POV)

Enable and select Odicto from the Home setup rows, then focus an eligible test field.

## Driving it with ADB and the visible app

Preconditions: the dedicated target is unlocked and the debug keyboard is selected. Build and install the separate keyboard trial host only under `tools/keyboard-interaction-host/README.md` and its device-preservation rules.

- Run the fixture's `voicefirst` and `typing` scenarios with `imePackage app.odicto.mobile.debug`; inspect the instrumentation `status` and summary rather than ADB's exit code alone.
- On a dedicated synthetic editor, focus a password and then a numeric field. Check the visible refusal for voice, emoji, and clipboard; confirm ordinary numeric typing works in the numeric field.
- Focus integer, signed, decimal, signed-decimal, numeric-password and phone fixtures. Confirm the keypad opens without expanding it manually, has no alphabetic page switch, and exposes only the appropriate symbols. Type synthetic values and verify exact host contents, Backspace, and Next/Done. Check portrait and landscape, light and dark, and large font settings. Return to a text field and confirm the compact start and normal letter keyboard. These device checks require an authorized isolated host and are separate from Robolectric coverage.
- The trial host's `numpad` scenario automates immediate presentation, symbol sets, real typing, exact host contents and selection, Backspace, balanced edits, and return to compact text and expanded letters. It supports both Odicto package names. It does not press Next/Done or change orientation, theme or font settings; check those separately. See the [trial host instructions](../../../../../tools/keyboard-interaction-host/README.md).

- Check `keyboard-hold-slow-app` in Chrome on a local page whose input handler blocks about 1 second per input (a busy loop in an `input` listener on a `textarea`). Type two letters fast, hold a third at once and release when the symbol cell is green: the symbol must replace the letter. Before 11 Dec 2026 the strip stayed green and the release wrote nothing.
- Check `keyboard-comma` on a phone and on a tablet. Hold comma with the finger on the left, the middle and the right of the key and release without a move: each gives a full stop. Roll the thumb a little: still a full stop. Move one clear step right: `!`. In the quick row do the same. A tick marks the opening of the strip.
- Check `keyboard-above-thumb` on the collapsed keyboard: hold comma, full stop, and Search or Send in a field of several lines. Every choice is readable above the thumb and nothing stays drawn over the header after the release. Before 24 Dec 2026 they opened on the key itself.
- Check `keyboard-newline` in a field of several lines that shows Done or Send (the trial host, or a chat app with a synthetic contact). Tap: the action. Hold and release: a new line, no action. Hold, slide left one cell, release: the action. Press and slide off the key: nothing. In a one-line field the key has no dots and a hold does nothing more than a tap. The three dots show on comma and on such an action key, in light and dark.
- Check `keyboard-refresh` in Chrome on a local page with `<input oninput="this.value = this.value.replace(/\D/g, '').replace(/(.{4})(?=.)/g, '$1 ')">` and a second field with `oninput="this.value = this.value"`. In the first, type 12 digits and hold Backspace until the field is empty without lifting. In the second, turn on caps lock and type three capitals; type `%=+` from the 123 page; tap two emoji; hold `g` and release for `&`. Before 23 Dec 2026 each of these stopped or fell back to small letters after one key. Then a page with two boxes, where the first one moves the focus to the filled second one when it is empty (`oninput="if (!this.value) other.focus()"`): hold Backspace in the first for two seconds. The second box keeps its text.
- Check `keyboard-reposition`: type `hello`, tap between `e` and `l`, tap Backspace once: `hllo`.
- Check `keyboard-backspace`: insert 👨‍👩‍👧‍👦, 🇮🇳 and 👍🏽 from the panel or a paste and press Backspace three times: one goes each time and no part stays behind. Hold Backspace in a synthetic password field and in an incognito tab's address bar until both are empty.
- Check `keyboard-capital` in a synthetic contact form: in the name field, type two words and swipe a third; each starts with a capital. After `Done.` swipe a word: it starts with a capital too.
- Check `keyboard-shift-hold` in an empty note: rest one thumb on Shift and type `nasa` with the other (`NASA`), lift Shift and type on in small letters. Repeat with a double tap and hold: the lock stays.
- Check `keyboard-picked-word` with Autocorrect on: type `becuase`, tap `because` on the strip, then a comma (`because,`). Repeat with Space (one space only) and with two Spaces (`because. `). Then pick a word, tap elsewhere in the text and press Space: a space is typed there.
- Check `keyboard-height`: focus a field, read `dumpsys window InputMethod | grep -o 'mGivenContentInsets=[^ ]*'`, leave the field and read it again for a second. The first number stays the same until the window has no surface. Before 23 Dec 2026 it fell to 0 (the whole window) about 0.3 s after the field was left, and an app whose field opened again within the next half second jumped up and down.
- Check `keyboard-terminal` in a terminal app: type `ls`, Backspace, Enter, and hold Backspace on a longer line.
- Check `keyboard-screen-reader` with TalkBack on: touch Shift and double-tap it twice (`On`, `Caps lock`), then choose lift to type in TalkBack's settings and type a word by touching and lifting.
- Check `keyboard-emoji`: open the emoji, tap three, tap the rail's Backspace once and then hold it. The text empties, the panel stays open, and the button goes away with the panel. With one pinned emoji, it sits at the left edge, above the first recent one.
- Check `keyboard-rail`: tap low on the space bar several times and confirm no panel opens; open emoji and clipboard from the left corner, also with the thumb on the screen edge; switch keyboards only on a dedicated device.

- Check `keyboard-order`, `keyboard-hold` and `keyboard-capital` on a synthetic editor. Type "we do it now" fast with both thumbs and compare the exact text. Hold `g` and release (`&`), slide one cell (`G`), or slide off the strip (`g`). On a wide split layout, repeat at both edges of the `g` key and verify `-` lines up with `h` on `123`. In a password fixture, hold `a` and check that one `@` appears on release. Move the cursor during another hold and confirm the old touch writes nothing. In an empty text field, wait for capital keys and the filled Shift arrow, then tap Shift once to return to lowercase. In an email field, verify lowercase from the start. The trial host does not automate these checks.

## Gotchas

- The trial updates the keyboard's recent emoji through real presses. Its own README defines what it may access and which controls it must never press.
- A successful `commitText` call alone is not proof that a host rendered the change.

- In Vocabulary hints, type a character and immediately hold Backspace without lifting/repressing to recover. Repeat with a longer synthetic phrase in both expanded and compact layouts. Verify continued deletion, stopping on release, and preservation of any pre-existing draft. The replay covers a typed character and first delete completing before a cursor report, including a net unchanged cursor.
