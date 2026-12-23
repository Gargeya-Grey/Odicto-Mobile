package app.odicto.mobile.plugins

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import app.odicto.mobile.BuildCapability
import app.odicto.mobile.R
import app.odicto.mobile.storage.ClipboardRepository
import app.odicto.mobile.storage.VoicePreferences
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.CapacitorPlugin
import com.getcapacitor.annotation.Permission
import com.getcapacitor.annotation.PermissionCallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

@CapacitorPlugin(
    name = "OdictoOnboarding",
    permissions = [
        Permission(alias = "microphone", strings = [Manifest.permission.RECORD_AUDIO]),
        Permission(alias = "notifications", strings = [Manifest.permission.POST_NOTIFICATIONS]),
    ],
)
class OnboardingPlugin : Plugin() {
    /**
     * The keyboard picker is a system dialog over the app, so the page never leaves the screen
     * and has no moment to re-check. Android reports the change here instead; the page re-reads
     * status on "statusChanged". The event carries no data.
     */
    private val keyboardWatcher = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) { notifyListeners("statusChanged", JSObject()) }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun load() {
        super.load()
        for (key in listOf(Settings.Secure.DEFAULT_INPUT_METHOD, Settings.Secure.ENABLED_INPUT_METHODS)) {
            runCatching { context.contentResolver.registerContentObserver(Settings.Secure.getUriFor(key), false, keyboardWatcher) }
        }
        // So do the tile in the shade and the mode buttons on the keyboard: both work while the page is on the screen.
        VoicePreferences.initialize(context)
        scope.launch {
            VoicePreferences.ready.first { it }
            VoicePreferences.state.map { Triple(it.enabled, it.paused, it.mode) }.distinctUntilChanged().drop(1)
                .collect { notifyListeners("statusChanged", JSObject()) }
        }
        // The keyboard panel has its own switch for the same setting; the page re-reads when either one changes.
        scope.launch {
            try {
                ClipboardRepository.get(context).data.map { it.automaticCapture }.distinctUntilChanged().drop(1)
                    .collect { notifyListeners("statusChanged", JSObject()) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { }
        }
    }

    override fun handleOnDestroy() {
        scope.cancel()
        runCatching { context.contentResolver.unregisterContentObserver(keyboardWatcher) }
        super.handleOnDestroy()
    }

    /** Null when the saved setting cannot be read, so the page can say so instead of claiming on or off. */
    private fun clipboardSaving(): Boolean? = try {
        runBlocking { ClipboardRepository.get(context).data.first().automaticCapture }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { null }

    @PluginMethod fun setClipboardSaving(call: PluginCall) {
        val enabled = call.getBoolean("enabled") ?: return call.reject("enabled is required")
        scope.launch {
            try {
                ClipboardRepository.get(context).setAutomaticCapture(enabled)
                call.resolve()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { call.reject("Could not save this choice") }
        }
    }

    @PluginMethod fun status(call: PluginCall) {
        // ENABLED_INPUT_METHODS is restricted to system/legacy-target apps on modern Android.
        // Use InputMethodManager's public list so onboarding cannot crash the process.
        val enabled = try {
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                ?.enabledInputMethodList
                ?.any { it.packageName == context.packageName } == true
        } catch (_: SecurityException) { false }
        val selected = try {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
                .orEmpty().startsWith(context.packageName + "/")
        } catch (_: SecurityException) { false }
        val microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val notifications = android.os.Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        // Ask BuildCapability rather than probing for a service the build may not ship.
        val overlay = BuildCapability.overlaySupported && Settings.canDrawOverlays(context)
        call.resolve(JSObject()
            .put("microphone", microphone)
            .put("imeEnabled", enabled)
            .put("imeSelected", selected)
            .put("notifications", notifications)
            .put("overlay", overlay)
            .put("overlaySupported", BuildCapability.overlaySupported)
            .put("clipboardSaving", clipboardSaving() ?: JSONObject.NULL))
    }
    /** Android's question that is on the screen now. One at a time: a second tap on the button is not a second question. */
    private class Question(val permission: String, val explained: Boolean, val askedAt: Long)
    private var question: Question? = null

    @PluginMethod fun requestMicrophone(call: PluginCall) = ask(call, "microphone", Manifest.permission.RECORD_AUDIO)
    @PluginMethod fun requestNotifications(call: PluginCall) {
        if (android.os.Build.VERSION.SDK_INT < 33) { call.resolve(); return }
        ask(call, "notifications", Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Resolves after the answer, so the page reads the new state and not the old one. */
    private fun ask(call: PluginCall, alias: String, permission: String) {
        val host = activity ?: return call.reject("Odicto is not in the foreground")
        host.runOnUiThread {
            if (question != null) { call.resolve(); return@runOnUiThread }
            question = Question(permission, ActivityCompat.shouldShowRequestPermissionRationale(host, permission), SystemClock.uptimeMillis())
            requestPermissionForAlias(alias, call, "answered")
        }
    }

    @PermissionCallback private fun answered(call: PluginCall?) {
        val asked = question
        question = null
        val host = activity
        if (asked != null && host != null && PermissionQuestion.wasNeverShown(
                granted = ContextCompat.checkSelfPermission(context, asked.permission) == PackageManager.PERMISSION_GRANTED,
                explainBefore = asked.explained,
                explainAfter = ActivityCompat.shouldShowRequestPermissionRationale(host, asked.permission),
                tookMs = SystemClock.uptimeMillis() - asked.askedAt,
            )) openSystemPage(asked.permission)
        call?.resolve()
    }

    /** Where Android still lets the user change a permission that it no longer asks about. */
    private fun openSystemPage(permission: String) {
        val microphone = permission == Manifest.permission.RECORD_AUDIO
        val page = if (microphone) Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
            else Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        try {
            context.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            // The system page has no hint of its own, and the microphone sits two levels down.
            if (microphone) Toast.makeText(context, R.string.allow_microphone_steps, Toast.LENGTH_LONG).show()
        } catch (_: ActivityNotFoundException) { }
    }
    @PluginMethod fun openKeyboardSettings(call: PluginCall) { context.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); call.resolve() }
    @PluginMethod fun showKeyboardPicker(call: PluginCall) { (context.getSystemService(InputMethodManager::class.java)).showInputMethodPicker(); call.resolve() }
    @PluginMethod fun openOverlaySettings(call: PluginCall) {
        if (!BuildCapability.overlaySupported) { call.reject("This build has no floating microphone"); return }
        context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); call.resolve()
    }
}
