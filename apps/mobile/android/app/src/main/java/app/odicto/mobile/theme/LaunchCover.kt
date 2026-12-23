package app.odicto.mobile.theme

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import app.odicto.mobile.R

/**
 * The launch picture, kept over the page until Home is really there.
 *
 * Android takes its own launch screen away with the app's first frame, and that frame is an empty web view. This view
 * looks exactly like Android's screen (same colour, same mark, same place), so the change cannot be seen. It goes when
 * the page says that Home is painted, or after [LIMIT_MS] if the page never does.
 *
 * It is a view over the page and not Android's own "keep the launch screen" switch: that one works by refusing to draw,
 * which can also hold back the frames that the page waits for before it answers.
 */
object LaunchCover {
    private const val LIMIT_MS = 3_000L
    private const val FADE_MS = 180L

    @JvmStatic fun show(activity: Activity) {
        val window = activity.window.decorView as? ViewGroup ?: return
        if (window.findViewById<View>(R.id.odicto_launch_cover) != null) return
        val themed = OdictoTheme.themed(activity, OdictoTheme.isNight(activity))
        val cover = View(themed).apply {
            id = R.id.odicto_launch_cover
            background = themed.getDrawable(R.drawable.odicto_splash)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            // A tap here must not press something on the page that cannot be seen yet.
            isClickable = true
            isSoundEffectsEnabled = false
        }
        window.addView(cover, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        cover.postDelayed({ lift(activity) }, LIMIT_MS)
    }

    /** Safe to call at any time, any number of times. */
    @JvmStatic fun lift(activity: Activity) {
        val cover = activity.window.decorView.findViewById<View>(R.id.odicto_launch_cover) ?: return
        // The page takes touches from here on, while the picture fades.
        cover.id = View.NO_ID
        cover.isClickable = false
        cover.animate().alpha(0f).setDuration(FADE_MS).withEndAction { (cover.parent as? ViewGroup)?.removeView(cover) }.start()
    }
}
