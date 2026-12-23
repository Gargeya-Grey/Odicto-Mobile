# History

The History tab lists what the user dictated, on this phone only. Each entry can be copied, searched and deleted. Home shows the two newest.

## Sub-features

- `history-list` shows the newest 200 dictations, newest first, with the time, and a small label when the text did not go in (`Not inserted`), only a part of it did (`Typing stopped`), or the dictation was cut short (`Incomplete`). No label is no claim that it went in: the line beside the microphone says at once when the field never showed the words.
- `history-search` filters by the text of the entries. Nothing leaves the phone.
- `history-delete` removes one entry: **Edit** in the title row turns each copy button into a delete button. **Done** turns it back. With more than 200 entries an older one moves up.
- `history-clear` removes every entry, also the ones older than the 200 on the page: **Edit**, then **Delete all**, which asks in the same place.
- `history-forget`: the Copy button on the keyboard and the floating microphone no longer offers a dictation that was deleted.

## How to get to it (user POV)

Tap the `History` tab, or `See all` next to the recent dictations on Home.

## Driving it with ADB and the visible app

Preconditions: the isolated target in the main skill, with synthetic dictations only. A personal phone shows private text on this page and on Home: take no screenshots there, and delete nothing there.

- Dictate three short synthetic sentences, open History and check the order, the copy button and `Show more` on a long one.
- Search for a word that one entry holds: one match. Search for a word that none holds: `No matching dictations`, with `Clear search`.
- Tap **Edit**, delete the middle entry, tap **Done**. The other two stay, on Home too.
- Tap **Edit**, **Delete all**, then **Cancel**: nothing changed. Tap **Delete all** again and confirm: `No dictations yet`.
- Close Odicto, open it again and open History: still empty. Open the options row of the microphone: no old text to copy.

## Gotchas

- The page hides a deleted row at once and brings it back when the phone could not delete it. Reopening the app is the real check.
- Entry texts are the user's own words. Evidence names counts and labels, never the text.
