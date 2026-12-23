package app.odicto.mobile.overlay

import app.odicto.mobile.storage.VoiceSettings

internal object VoiceOverlayPolicy {
    /** A paused app stays out of the way: protected apps refuse to run while an overlay is drawn. */
    fun shouldStart(settings: VoiceSettings, overlayAllowed: Boolean): Boolean = settings.enabled && !settings.paused && overlayAllowed

    /** The settings after a tap on the quick-settings tile, or null when Android's overlay permission has to come first. */
    fun tapped(settings: VoiceSettings, overlayAllowed: Boolean): VoiceSettings? = when {
        !overlayAllowed -> null
        shouldStart(settings, overlayAllowed = true) -> settings.copy(paused = true)
        else -> settings.copy(enabled = true, paused = false)
    }
}
