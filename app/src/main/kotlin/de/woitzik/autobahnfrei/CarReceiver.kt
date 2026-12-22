package de.woitzik.autobahnfrei

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/** Starts the drive when the phone connects to the chosen car by Bluetooth and stops it afterwards. */
class CarReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        if (device == null || device.address != Car.address(context)) return
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                Log.i(TAG, "car connected")
                try {
                    DriveService.start(context)
                } catch (e: RuntimeException) { // the system may forbid starts from the background
                    Log.w(TAG, "cannot start by itself: $e")
                    remind(context)
                }
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                Log.i(TAG, "car disconnected")
                context.getSystemService(NotificationManager::class.java).cancel(REMINDER)
                if (DriveService.running) DriveService.close(context)
            }
        }
    }

    private companion object {
        const val REMINDER = 2
    }

    private fun remind(c: Context) {
        val manager = c.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("car", c.getString(R.string.car_channel), NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, 2, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        manager.notify(
            REMINDER,
            Notification.Builder(c, "car").setSmallIcon(R.drawable.ic_drive).setContentTitle(c.getString(R.string.app_name))
                .setContentText(c.getString(R.string.tap_to_start)).setContentIntent(open).setAutoCancel(true).build(),
        )
    }
}

/** The car the user picked. */
object Car {
    private fun prefs(c: Context) = c.getSharedPreferences("car", Context.MODE_PRIVATE)
    fun address(c: Context): String? = prefs(c).getString("address", null)
    fun name(c: Context): String? = prefs(c).getString("name", null)
    fun set(c: Context, address: String?, name: String?) = prefs(c).edit().putString("address", address).putString("name", name).apply()
}
