package app.odicto.mobile.theme

import android.app.Activity
import android.app.UiModeManager
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.WindowCompat
import app.odicto.mobile.R

/** Brings the app screen's own chrome (system bars, window background) in line with the saved appearance. */
object AppearanceApplier {
    private fun nightMode(appearance: Appearance) = when (appearance) {
        Appearance.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        Appearance.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
        Appearance.DARK -> AppCompatDelegate.MODE_NIGHT_YES
    }

    /**
     * Android draws the launch screen before the app runs, so it has to know the choice beforehand. It keeps this per
     * app, and does nothing when the value is the same.
     */
    private fun tellAndroid(activity: Activity, appearance: Appearance) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        activity.getSystemService(UiModeManager::class.java)?.setApplicationNightMode(when (appearance) {
            Appearance.SYSTEM -> UiModeManager.MODE_NIGHT_AUTO
            Appearance.LIGHT -> UiModeManager.MODE_NIGHT_NO
            Appearance.DARK -> UiModeManager.MODE_NIGHT_YES
        })
    }

    /** Before the activity's own onCreate, so the very first frame already uses the right day/night resources. */
    @JvmStatic fun beforeCreate(activity: Activity) {
        AppearanceStore.initialize(activity)
        AppCompatDelegate.setDefaultNightMode(nightMode(AppearanceStore.current))
    }

    /** Call on the main thread: after create, after the choice changes, and when the phone's setting changes. */
    @JvmStatic fun apply(activity: Activity, webView: View?) {
        val appearance = AppearanceStore.current
        AppCompatDelegate.setDefaultNightMode(nightMode(appearance))
        tellAndroid(activity, appearance)
        val night = OdictoTheme.isNight(activity, appearance)
        val canvas = OdictoTheme.themed(activity, night).getColor(R.color.odicto_canvas)
        val window = activity.window
        // Shows where the page has not drawn yet, such as while the keyboard slides away.
        window.setBackgroundDrawable(ColorDrawable(canvas))
        @Suppress("DEPRECATION")
        window.statusBarColor = canvas
        @Suppress("DEPRECATION")
        window.navigationBarColor = canvas
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        // The page's own background paints almost at once, but the first frame and any over-scroll show this.
        webView?.setBackgroundColor(canvas)
    }
}