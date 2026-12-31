package pl.unomaps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobParameters
import android.app.job.JobService
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

private const val NOTE = 7

/** Keeps the app running while areas come, and says how far they are. */
class DownloadService : Service() {
    private val scope = MainScope()
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("offline", getString(R.string.offline_title), NotificationManager.IMPORTANCE_LOW),
        )
        startForeground(NOTE, note(0f), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        if (watching?.isActive != true) watching = scope.launch {
            val areas = (application as App).offline
            var said = 0
            snapshotFlow { areas.progress }.onEach { progress ->
                val part = if (progress.isEmpty()) 1f else progress.values.average().toFloat()
                // Android drops notifications that change too often.
                val percent = (part * 100).roundToInt()
                if (percent != said) getSystemService(NotificationManager::class.java).notify(NOTE, note(part))
                said = percent
            }.first { it.isEmpty() }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun note(part: Float): Notification = Notification.Builder(this, "offline")
        .setSmallIcon(R.drawable.ic_s_download)
        .setContentTitle(getString(R.string.offline_downloading))
        .setProgress(100, (part * 100).roundToInt(), false)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )
        .build()

    /** Android allows such a service only so many hours a day; the download goes on while the app lives. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() = scope.cancel()

    companion object {
        /** Android refuses this to an app nobody is looking at, which then downloads without it. */
        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, DownloadService::class.java))
            } catch (refused: IllegalStateException) {
                Log.i("unoMaps", "downloading without a notification", refused)
            }
        }
    }
}

/** Woken by Android once a day, on a suitable network, to renew areas that are growing old. */
class OfflineJob : JobService() {
    private val scope = MainScope()

    override fun onStartJob(params: JobParameters): Boolean {
        scope.launch {
            (application as App).offline.renewDue()
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        scope.cancel()
        return false
    }
}
