package app.odicto.mobile.ime

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * A held letter's symbol in an app that reports the cursor late. Found on a phone on 11 Dec 2026: two quick
 * letters and a held third in a page whose script was busy left the letter in place and dropped the symbol.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@LooperMode(LooperMode.Mode.PAUSED)
class HeldSymbolSlowEditorTest {
    private fun DelayedEditorReplayFixture.report(from: Int, to: Int) = controller.onSelectionChanged(from, from, to, to, -1, -1)

    private fun fixture(text: String = "") = DelayedEditorReplayFixture(text).also { it.editor.delay = 10 }

    @Test fun aHeldSymbolIsInsertedInAQuietEditor() {
        fixture().use { f ->
            f.tap("a"); f.advance(60)
            f.tap("s"); f.advance(200)
            f.press("d"); f.advance(700)
            f.release("d"); f.advance(200)
            assertEquals("As$", f.editor.text)
        }
    }

    @Test fun cursorReportsForEarlierLettersThatArriveDuringTheHoldDoNotDropTheSymbol() {
        fixture().use { f ->
            f.tap("a"); f.advance(40, notify = false)
            f.tap("s"); f.advance(40, notify = false)
            f.press("d"); f.advance(350, notify = false)
            // The strip is open. The app now reports each letter in turn, the oldest first.
            f.report(0, 1); f.advance(50, notify = false)
            f.report(1, 2); f.advance(50, notify = false)
            f.report(2, 3); f.advance(50, notify = false)
            f.release("d"); f.advance(200, notify = false)
            assertEquals("As$", f.editor.text)
        }
    }

    @Test fun cursorReportsThatArriveBeforeTheStripOpensDoNotStopItFromOpening() {
        fixture().use { f ->
            f.tap("a"); f.advance(40, notify = false)
            f.tap("s"); f.advance(40, notify = false)
            f.press("d"); f.advance(100, notify = false)
            f.report(0, 1); f.advance(50, notify = false)
            f.report(1, 2); f.advance(50, notify = false)
            f.advance(500, notify = false)
            f.release("d"); f.advance(200, notify = false)
            f.report(2, 3); f.advance(50, notify = false)
            assertEquals("As$", f.editor.text)
        }
    }

    @Test fun aLetterAfterLateReportsIsStillTypedOnTouchDownAndItsSymbolReplacesIt() {
        fixture().use { f ->
            f.tap("a"); f.advance(40, notify = false)
            f.tap("s"); f.advance(40, notify = false)
            f.tap("d"); f.advance(40, notify = false)
            f.report(0, 1); f.advance(30, notify = false)
            f.report(1, 2); f.advance(30, notify = false)
            // The reports are still behind when the next key goes down.
            f.press("f"); f.advance(30, notify = false)
            assertEquals("the letter does not wait for the release", "Asdf", f.editor.text)
            f.report(2, 3); f.advance(400, notify = false)
            f.report(3, 4); f.advance(100, notify = false)
            f.release("f"); f.advance(200, notify = false)
            assertEquals("Asd_", f.editor.text)
        }
    }

    @Test fun aReportThatRepeatsAnOldPositionDuringTheHoldIsOverruledByTheFieldItself() {
        fixture().use { f ->
            f.tap("a"); f.advance(200)
            f.tap("s"); f.advance(200)
            f.press("d"); f.advance(400, notify = false)
            // Not a step forward: the app repeats a position the keyboard already had confirmed.
            f.report(1, 2); f.advance(100, notify = false)
            f.release("d"); f.advance(200, notify = false)
            assertEquals("the field says the cursor is after the d, so the symbol goes in", "As$", f.editor.text)
        }
    }

    @Test fun aCursorMovedBackInsideTheTypedTextDuringTheHoldKeepsTheSymbolOutAndSaysSo() {
        fixture().use { f ->
            f.tap("a"); f.advance(200)
            f.tap("s"); f.advance(200)
            f.press("d"); f.advance(400, notify = false)
            f.editor.cursor = 1; f.editor.selectionEnd = 1; f.editor.publishReads()
            f.report(3, 1); f.advance(100, notify = false)
            f.release("d"); f.advance(200, notify = false)
            assertEquals("Asd", f.editor.text)
            val banner = f.root.findViewById<android.widget.TextView>(app.odicto.mobile.R.id.ime_notice)
            assertEquals(android.view.View.VISIBLE, banner.visibility)
            assertEquals("Couldn't add the symbol. Check the text.", banner.text.toString())
        }
    }

    @Test fun aFieldWithNoAbsolutePositionStillTakesTheSymbolWhileTheKeyboardsCountIsUndoubted() {
        fixture().use { f ->
            f.editor.absolute = false
            f.tap("a"); f.advance(200)
            f.press("s"); f.advance(500)
            f.release("s"); f.advance(200)
            assertEquals("A#", f.editor.text)
        }
    }

    @Test fun aFieldWithNoAbsolutePositionRefusesTheSymbolWhenTheTextBeforeTheCursorIsNotWhatWasTyped() {
        // Found by review on 11 Dec 2026: the cursor moved behind an earlier, equal letter before its report came,
        // and the one letter before the cursor was taken as proof.
        fixture("xa y").use { f ->
            f.editor.absolute = false
            f.press("a"); f.advance(500, notify = false)
            assertEquals("xa ya", f.editor.text)
            f.editor.cursor = 2; f.editor.selectionEnd = 2
            f.editor.readCursor = 2; f.editor.readEnd = 2
            f.release("a"); f.advance(200, notify = false)
            assertEquals("xa ya", f.editor.text)
            assertEquals(2, f.editor.cursor)
        }
    }

    @Test fun aCursorMovedBackWhileLettersAreStillUnreportedIsNotTakenForTyping() {
        // Found by review on 11 Dec 2026: a move from the end back into the typed text looked like a late report.
        fixture().use { f ->
            for (key in listOf("a", "b", "c", "Space")) { f.tap(key); f.advance(10, notify = false) }
            f.advance(200, notify = false)
            assertEquals("Abc ", f.editor.text)
            f.editor.cursor = 1; f.editor.selectionEnd = 1
            f.editor.readCursor = 1; f.editor.readEnd = 1
            f.report(4, 1)
            f.tap("Space"); f.advance(200, notify = false)
            assertEquals("A bc ", f.editor.text)
        }
    }

    @Test fun aFieldWithNoAbsolutePositionRefusesTheSymbolAfterADoubtfulReport() {
        fixture().use { f ->
            f.editor.absolute = false
            f.tap("a"); f.advance(200)
            f.tap("s"); f.advance(200)
            f.press("d"); f.advance(400, notify = false)
            f.report(1, 2); f.advance(100, notify = false)
            f.release("d"); f.advance(200, notify = false)
            assertEquals("Asd", f.editor.text)
        }
    }

    @Test fun aRealCursorMoveDuringTheHoldStillKeepsTheSymbolOut() {
        fixture("hello ").use { f ->
            f.tap("a"); f.advance(200)
            f.press("s"); f.advance(400, notify = false)
            // The user's other hand, or the app, puts the cursor at the start of the field.
            f.editor.cursor = 0; f.editor.selectionEnd = 0; f.editor.publishReads()
            f.report(8, 0)
            f.advance(100, notify = false)
            f.release("s"); f.advance(200, notify = false)
            assertEquals("nothing is replaced at a cursor the keyboard did not put there", "hello as", f.editor.text)
        }
    }
}
