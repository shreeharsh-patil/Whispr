package app.bolipi.ui

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.bolipi.access.DictationAccessibilityService

/** What the user has allowed, looked at again whenever the app comes back to the front. */
class Allowed(val microphone: Boolean, val accessibility: Boolean, val askMicrophone: () -> Unit)

@Composable
fun rememberAllowed(): Allowed {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var mic by remember { mutableStateOf(hasMicrophone(context)) }
    var access by remember { mutableStateOf(DictationAccessibilityService.isEnabled(context)) }
    val running by DictationAccessibilityService.isRunning.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        mic = hasMicrophone(context)
        access = DictationAccessibilityService.isEnabled(context)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        mic = hasMicrophone(context)
        // refused for good: Android shows no question any more, only the settings help
        if (!mic && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.RECORD_AUDIO)) context.openAppInfo()
    }
    return Allowed(mic, access || running) {
        launcher.launch(buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS) // for the "is listening" notice
        }.toTypedArray())
    }
}

private fun hasMicrophone(context: Context) = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

fun Context.openAppInfo() = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))

/** Goes to the service's own page where phones allow it, else to the list. */
fun Context.openAccessibilitySettings() {
    val me = ComponentName(this, DictationAccessibilityService::class.java).flattenToString()
    // the list is marked with the service, which many phones then scroll to and highlight
    open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", me).putExtra(":settings:show_fragment_args", android.os.Bundle().apply { putString(":settings:fragment_args_key", me) }))
}

private fun Context.open(intent: Intent) {
    if (this !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try { startActivity(intent) } catch (_: ActivityNotFoundException) {}
}
