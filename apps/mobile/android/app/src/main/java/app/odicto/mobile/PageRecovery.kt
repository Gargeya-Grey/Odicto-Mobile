package app.odicto.mobile

import android.os.SystemClock
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebView
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import app.odicto.mobile.theme.LaunchCover
import com.getcapacitor.WebViewListener

/**
 * Answers for the page when its process ends.
 *
 * The page runs in a process of its own, which can crash, and which Android may stop to get memory back. An app without an
 * answer is ended with it, and the keyboard, a recording and the floating microphone live in this app's process.
 *
 * A lost page opens again under the launch picture: at once when it is on screen, otherwise when the user returns to it, so
 * nothing takes back the memory that Android just freed. A page that is lost on screen right after it opened again would go
 * round in circles, so then the screen closes.
 */
internal class PageRecovery(private val activity: AppCompatActivity) : WebViewListener() {
    @RequiresApi(26)
    override fun onRenderProcessGone(webView: WebView, detail: RenderProcessGoneDetail): Boolean {
        val onScreen = activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        if (onScreen && SystemClock.elapsedRealtime() - reopenedAt < AGAIN_MS) {
            LaunchCover.show(activity)
            activity.finish()
        } else {
            // An observer that joins a started screen hears "start" at once.
            activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = reopen()
            })
        }
        return true
    }

    private fun reopen() {
        reopenedAt = SystemClock.elapsedRealtime()
        LaunchCover.show(activity)
        activity.recreate()
    }

    internal companion object {
        const val AGAIN_MS = 10_000L
        /** When a lost page last opened again. It outlives the screen that is replaced. */
        var reopenedAt = -AGAIN_MS
    }
}
