package app.odicto.mobile.ime

import android.inputmethodservice.InputMethodService
import android.os.Binder
import android.os.Looper
import android.text.InputType
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import app.odicto.mobile.R
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

/**
 * An app makes room for the keyboard by the height that the keyboard last reported. Android keeps the report of a
 * hidden keyboard for a moment, and uses it at once when a field opens within that moment.
 */
@RunWith(RobolectricTestRunner::class)
// Robolectric can show a keyboard window only on its older Android image.
@Config(sdk = [28], qualifiers = "w411dp-h891dp")
@LooperMode(LooperMode.Mode.PAUSED)
class KeyboardHeightReportTest {
    private val owner by lazy {
        Robolectric.buildService(OdictoImeService::class.java).create().also {
            // Android names the keyboard's window and its field before it asks to see it.
            val android = it.get().onCreateInputMethodInterface()
            android.attachToken(Binder())
            android.startInput(BaseInputConnection(View(it.get()), true), EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT })
        }
    }
    private val service get() = owner.get()

    @After fun tearDown() { owner.destroy() }

    private fun settle() = shadowOf(Looper.getMainLooper()).idle()
    private fun show() { service.showWindow(true); settle() }
    private fun hide() { service.hideWindow(); settle() }
    private val windowHeight get() = service.window!!.window!!.decorView.height
    private fun reportedHeight(): Int =
        windowHeight - InputMethodService.Insets().also(service::onComputeInsets).contentTopInsets

    @Test fun aHiddenKeyboardReportsTheHeightItOpensWith() {
        show()
        val opened = reportedHeight()
        assertTrue("the header alone is less than the window: $opened of $windowHeight", opened in 1 until windowHeight)
        hide()
        assertEquals(opened, reportedHeight())
    }

    @Test fun aKeyboardThatWasHiddenWithItsKeysOpenReportsTheHeaderAgain() {
        show()
        val opened = reportedHeight()
        service.window!!.window!!.decorView.findViewById<View>(R.id.ime_keyboard_toggle).performClick()
        settle()
        assertTrue("the keys take more room than the header", reportedHeight() > opened)
        hide()
        assertEquals(opened, reportedHeight())
    }

    @Test fun besideAHardwareKeyboardTheAppKeepsTheWholeScreen() {
        RuntimeEnvironment.setQualifiers("+keysexposed-qwerty")
        show()
        assertEquals(0, reportedHeight())
    }
}
