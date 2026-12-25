package pl.unomaps

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat

/**
 * Offers to open the app when a car connects over Bluetooth. Android does not let an app open itself from the
 * background, so this is a notification the driver taps.
 */
class CarPrompt : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_CONNECTED) return
        if (!context.getSharedPreferences("settings", Context.MODE_PRIVATE).getBoolean("carPrompt", false)) return
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED &&
            android.os.Build.VERSION.SDK_INT >= 31
        ) return
        val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        val kind = device?.bluetoothClass?.deviceClass ?: return
        if (kind != BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO && kind != BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE) return

        val notifications = context.getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel("car", context.getString(R.string.car_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val open = PendingIntent.getActivity(
            context,
            0,
            Intent(context, MainActivity::class.java).putExtra(EXTRA_DRIVE, true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        notifications.notify(
            2,
            NotificationCompat.Builder(context, "car")
                .setSmallIcon(R.drawable.ic_navigation)
                .setContentTitle(context.getString(R.string.car_connected))
                .setContentText(context.getString(R.string.car_open))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }
}
