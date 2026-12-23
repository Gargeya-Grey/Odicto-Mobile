package app.odicto.mobile.recording

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build

/**
 * Music from the phone's own speaker would end up in the recording, so Android pauses it for an app that asks to have the sound
 * to itself. Returns what gives the sound back; the player then goes on by itself. Without music nothing is asked, and never
 * during a call. Both calls go to another process: keep them off the main thread.
 */
internal fun pauseMusic(context: Context): () -> Unit {
    val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return {}
    if (!audio.isMusicActive || audio.mode != AudioManager.MODE_NORMAL) return {}
    if (Build.VERSION.SDK_INT >= 26) {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .build()
        audio.requestAudioFocus(request)
        return { audio.abandonAudioFocusRequest(request) }
    }
    val listener = AudioManager.OnAudioFocusChangeListener {}
    @Suppress("DEPRECATION") audio.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
    return { @Suppress("DEPRECATION") audio.abandonAudioFocus(listener) }
}
