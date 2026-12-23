package app.odicto.mobile.plugins

import app.odicto.mobile.theme.Appearance
import app.odicto.mobile.theme.AppearanceApplier
import app.odicto.mobile.theme.AppearanceStore
import app.odicto.mobile.theme.LaunchCover
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin

/**
 * The one light/dark switch. The app screens read and write it here; the keyboard and the floating
 * microphone watch [AppearanceStore] and rebuild themselves when it changes.
 */
@CapacitorPlugin(name = "OdictoAppearance")
class AppearancePlugin : Plugin() {
    private fun answer() = JSObject().put("appearance", AppearanceStore.current.wire)

    @PluginMethod fun get(call: PluginCall) {
        AppearanceStore.initialize(context)
        call.resolve(answer())
    }

    /** The page has painted Home, so the launch picture can go. */
    @PluginMethod fun contentReady(call: PluginCall) {
        val host = activity ?: return call.resolve()
        host.runOnUiThread {
            LaunchCover.lift(host)
            // Android's own launch timing ("Fully drawn") then ends where the user sees Home.
            host.reportFullyDrawn()
            call.resolve()
        }
    }

    @PluginMethod fun set(call: PluginCall) {
        val requested = Appearance.parseOrNull(call.getString("appearance")) ?: return call.reject("Unknown appearance")
        AppearanceStore.set(context, requested)
        val host = activity
        if (host == null) {
            call.resolve(answer())
            return
        }
        host.runOnUiThread {
            AppearanceApplier.apply(host, bridge?.webView)
            call.resolve(answer())
        }
    }
}