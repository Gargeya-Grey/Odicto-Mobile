package app.odicto.mobile

import android.content.pm.PackageInfo
import android.os.Looper
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.ServiceWorkerWebSettings
import android.webkit.WebView
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import org.robolectric.shadows.ShadowWebView
import java.time.Duration

/**
 * The page runs in a process of its own. When that one crashes, or Android stops it to get memory back, Android also ends an
 * app that has no answer for it, and the keyboard is in that app.
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [35], shadows = [PageRecoveryTest.NoWorkers::class])
class PageRecoveryTest {
    /** Capacitor asks for this while it opens the page; Robolectric has no web engine to give it. */
    @Implements(ServiceWorkerController::class)
    class NoWorkers {
        companion object {
            @JvmStatic @Implementation fun getInstance(): ServiceWorkerController = object : ServiceWorkerController() {
                override fun getServiceWorkerWebSettings(): ServiceWorkerWebSettings = throw UnsupportedOperationException()
                override fun setServiceWorkerClient(client: ServiceWorkerClient?) = Unit
            }
        }
    }

    private val screen: ActivityController<MainActivity> = Robolectric.buildActivity(MainActivity::class.java)

    @Before fun prepare() {
        PageRecovery.reopenedAt = -PageRecovery.AGAIN_MS
        ShadowWebView.setCurrentWebViewPackage(PackageInfo().apply {
            packageName = "com.google.android.webview"
            versionName = "143.0.0.0"
        })
    }

    @After fun close() {
        pass(60_000)
        if (!screen.get().isDestroyed) screen.close()
    }

    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** The page's process ends. True means that Odicto answered for it, so Android leaves the app alone. */
    private fun losePage(): Boolean {
        val web: WebView = screen.get().bridge.webView
        return shadowOf(web).webViewClient.onRenderProcessGone(web, object : RenderProcessGoneDetail() {
            override fun didCrash() = true
            override fun rendererPriorityAtExit() = 0
        })
    }

    @Test fun aPageThatCrashesIsOpenedAgainAndTheKeyboardLives() {
        val first = screen.setup().get()
        assertTrue("the app lives on", losePage())
        assertNotNull("the launch picture, not a dead page", first.window.decorView.findViewById<View>(R.id.odicto_launch_cover))
        pass(100)
        assertNotSame("a new page", first, screen.get())
        assertFalse(screen.get().isFinishing)
    }

    /** Android takes the page's memory back mostly while something else is in front. Opening it again at once would take it right back. */
    @Test fun aPageLostInTheBackgroundIsOpenedAgainWhenTheUserReturns() {
        val first = screen.setup().get()
        screen.pause().stop()
        assertTrue(losePage())
        pass(5_000)
        assertSame("nothing happens while nobody looks", first, screen.get())
        screen.restart().start().resume()
        pass(100)
        assertNotSame(first, screen.get())
        assertFalse(screen.get().isFinishing)
    }

    /** A page that cannot live must not open again and again. */
    @Test fun aPageThatCrashesAtOnceAgainClosesTheApp() {
        val first = screen.setup().get()
        assertTrue(losePage()); pass(100)
        val second = screen.get()
        assertNotSame(first, second)
        assertTrue(losePage()); pass(100)
        assertSame(second, screen.get())
        assertTrue(second.isFinishing)
    }

    @Test fun aCrashMuchLaterIsAFirstOneAgain() {
        val first = screen.setup().get()
        assertTrue(losePage()); pass(60_000)
        val second = screen.get()
        assertNotSame(first, second)
        assertTrue(losePage()); pass(100)
        assertNotSame(second, screen.get())
        assertFalse(screen.get().isFinishing)
    }
}
