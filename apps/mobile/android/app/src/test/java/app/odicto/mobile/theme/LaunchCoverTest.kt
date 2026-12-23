package app.odicto.mobile.theme

import android.app.UiModeManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import app.odicto.mobile.R
import app.odicto.mobile.plugins.AppearancePlugin
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import java.time.Duration

/** Opening Odicto: one picture in the app's own theme, then Home. Never an empty page, never a flash of the other theme. */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [35], shadows = [LaunchCoverTest.PluginHost::class])
class LaunchCoverTest {
    @Implements(Plugin::class)
    class PluginHost {
        @Implementation fun getActivity(): AppCompatActivity? = host
        companion object { var host: AppCompatActivity? = null }
    }

    private class Call(name: String) : PluginCall(null, "OdictoAppearance", "test", name, JSObject()) {
        var finished = false
        override fun resolve() { finished = true }
        override fun resolve(data: JSObject) { finished = true }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var activity: AppCompatActivity

    @Before fun open() {
        AppearanceStore.reset()
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).also { it.get().setTheme(R.style.AppTheme_NoActionBar) }.setup().get()
        PluginHost.host = activity
    }

    @After fun close() {
        PluginHost.host = null
        context.getSharedPreferences("odicto-appearance", Context.MODE_PRIVATE).edit().clear().commit()
        AppearanceStore.reset()
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    private fun window() = activity.window.decorView as ViewGroup
    private fun top(): View = window().getChildAt(window().childCount - 1)
    private fun covers(view: View) = view.width == window().width && view.height == window().height && view.alpha == 1f

    @Test fun thePictureStaysUntilThePageSaysHomeIsPainted() {
        val page = window().childCount
        LaunchCover.show(activity); pass(1)
        assertEquals(page + 1, window().childCount)
        pass(1_000)
        assertTrue("still loading", covers(top()))

        val call = Call("contentReady")
        AppearancePlugin().contentReady(call); pass(1_000)
        assertTrue(call.finished)
        assertEquals("only the page is left", page, window().childCount)

        AppearancePlugin().contentReady(Call("contentReady")); pass(1_000)
        assertEquals("a second call has nothing to do", page, window().childCount)
    }

    /** A page that fails to load must not hide behind the picture for ever. */
    @Test fun aPageThatNeverAnswersIsShownAnyway() {
        val page = window().childCount
        LaunchCover.show(activity)
        pass(2_500)
        assertEquals("still loading", page + 1, window().childCount)
        assertTrue(covers(top()))
        pass(1_500)
        assertEquals(page, window().childCount)
    }

    @Test fun aTapOnThePictureDoesNotReachThePageUnderIt() {
        LaunchCover.show(activity); pass(1)
        val now = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 20f, 20f, 0)
        try { assertTrue(top().dispatchTouchEvent(down)) } finally { down.recycle() }
    }

    /** The phone is light and Odicto is set to dark: the picture is dark. */
    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun thePictureUsesTheThemeChosenInOdicto() {
        for (choice in listOf(Appearance.DARK, Appearance.LIGHT)) {
            AppearanceStore.set(context, choice)
            LaunchCover.show(activity); pass(1)
            val picture = Bitmap.createBitmap(window().width, window().height, Bitmap.Config.ARGB_8888)
            top().draw(Canvas(picture))
            val canvas = OdictoTheme.themed(activity, choice == Appearance.DARK).getColor(R.color.odicto_canvas)
            assertEquals("$choice", canvas, picture.getPixel(3, 3))
            LaunchCover.lift(activity); pass(1_000)
        }
    }

    /** Android draws its own launch screen before the app runs, so it has to be told the choice. */
    @Test fun androidRemembersTheChoiceForItsOwnLaunchScreen() {
        val phone = shadowOf(context.getSystemService(UiModeManager::class.java))
        for ((choice, mode) in listOf(Appearance.DARK to UiModeManager.MODE_NIGHT_YES, Appearance.LIGHT to UiModeManager.MODE_NIGHT_NO, Appearance.SYSTEM to UiModeManager.MODE_NIGHT_AUTO)) {
            AppearanceStore.set(context, choice)
            AppearanceApplier.apply(activity, null)
            assertEquals("$choice", mode, phone.applicationNightMode)
        }
        assertFalse(phone.applicationNightMode == UiModeManager.MODE_NIGHT_CUSTOM)
    }
}
