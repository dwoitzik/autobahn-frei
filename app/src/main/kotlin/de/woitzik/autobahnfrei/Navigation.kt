package de.woitzik.autobahnfrei

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import de.woitzik.autobahnfrei.core.Camera

/**
 * Reads the next instruction from the notification of Google Maps and, if switched on, passes warnings of Blitzer.de
 * on to the car screen. Android can only allow access to all notifications; everything from other apps is dropped
 * here unread, and nothing is stored or logged.
 */
class Navigation : NotificationListenerService() {
    override fun onListenerConnected() = activeNotifications.orEmpty().forEach(::read)
    override fun onNotificationPosted(n: StatusBarNotification) = read(n)

    override fun onNotificationRemoved(n: StatusBarNotification) {
        if (n.packageName == MAPS && n.key == source) title = null
        if (n.packageName == BLITZER) CarMessage.camera(this, n.key, null)
    }

    override fun onListenerDisconnected() {
        title = null
    }

    private fun warning(n: StatusBarNotification) {
        if (!DriveService.onAutobahn || !cameras(this) || n.notification.channelId?.startsWith("active-warning") != true) return
        val text = n.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val camera = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { Camera.parse(it, text) } ?: return
        if (CarScreen.connected(this)) CarMessage.camera(this, n.key, camera) // on the phone Blitzer.de shows it itself
    }

    private fun read(n: StatusBarNotification) {
        if (n.packageName == BLITZER) return warning(n)
        if (n.packageName != MAPS || !n.isOngoing) return
        source = n.key
        title = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    }

    companion object {
        private const val MAPS = "com.google.android.apps.maps"
        const val BLITZER = "de.blitzer.plus"
        private var source: String? = null

        /** The current instruction with its distance, null without a route. */
        @Volatile var title: String? = null; private set

        private fun prefs(c: Context) = c.getSharedPreferences("navigation", Context.MODE_PRIVATE)
        fun cameras(c: Context) = prefs(c).getBoolean("cameras", false)
        fun setCameras(c: Context, on: Boolean) = prefs(c).edit().putBoolean("cameras", on).apply()

        fun allowed(c: Context): Boolean {
            val list = Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
            return list.split(':').any { ComponentName.unflattenFromString(it)?.packageName == c.packageName }
        }
    }
}
