package pl.unomaps

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

private const val STOP = "pl.unomaps.STOP_DRIVING"

/** Keeps driving mode warning while the app is out of sight. The work itself is the Navigator's. */
class DriveService : Service() {
    companion object {
        /** Whether it is in the foreground: until then, stopping it from outside would crash the app. */
        var up = false
            private set
    }

    override fun onDestroy() {
        up = false
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val navigator = (application as App).navigator
        // Once asked for, it must go to the foreground, even if the drive has ended in the meantime.
        ServiceCompat.startForeground(this, 3, notice(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        up = true
        if (intent?.action == STOP || !navigator.cruising) {
            navigator.stopCruise()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notice(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel("drive", getString(R.string.drive_mode), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 0, Intent(this, DriveService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, "drive")
            .setSmallIcon(R.drawable.ic_navigation)
            .setContentTitle(getString(R.string.drive_mode))
            .setContentText(getString(R.string.drive_notice))
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(0, getString(R.string.stop_navigation), stop)
            .build()
    }
}
