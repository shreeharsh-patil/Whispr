package app.bolipi.dictation

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import app.bolipi.R
import app.bolipi.graph
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Exists only while the microphone is open: it shows the notification and keeps the process running. */
class RecordingService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    private val scope = MainScope()

    override fun onCreate() {
        super.onCreate()
        try {
            ServiceCompat.startForeground(this, 1, notification(), if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        } catch (e: RuntimeException) { // not allowed to start now: the accessibility service still keeps the process alive
            Log.w("Bolipi", "no recording notification", e)
            stopSelf()
            return
        }
        // stops itself, so that it is never stopped before it has shown its notification, which Android punishes
        scope.launch {
            graph.controller.state.first { it !is DictationState.Listening }
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> graph.controller.stop()
            CANCEL -> graph.controller.cancel()
        }
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.recording_channel), NotificationManager.IMPORTANCE_LOW))
        fun action(name: String, code: Int) =
            PendingIntent.getService(this, code, Intent(this, RecordingService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_mark)
            .setContentTitle(getString(R.string.recording_title))
            .setContentText(getString(R.string.recording_text))
            .setOngoing(true)
            .setUsesChronometer(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.cancel), action(CANCEL, 1))
            .addAction(0, getString(R.string.finish), action(STOP, 2))
            .build()
    }

    companion object {
        private const val CHANNEL = "recording"
        private const val STOP = "stop"
        private const val CANCEL = "cancel"

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, RecordingService::class.java))
            } catch (e: RuntimeException) {
                Log.w("Bolipi", "no recording service", e)
            }
        }
    }
}
