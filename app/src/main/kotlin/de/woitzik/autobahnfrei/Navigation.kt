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
 * here unread. Only the diagnosis log, when switched on, stores instructions of Google Maps, see [Recorder].
 */
class Navigation : NotificationListenerService() {
    /**
     * Stays connected between drives. Disconnecting would save next to nothing, and Android does not connect reliably
     * again: in version 1.1.0 the route and the cameras were missing on every real drive because of that.
     */
    override fun onListenerConnected() {
        current = this
        readAll()
    }

    private fun readAll() = try {
        activeNotifications.orEmpty().forEach(::read)
    } catch (e: RuntimeException) { // disconnected in this moment
        android.util.Log.w(TAG, "listener: $e")
    }

    override fun onNotificationPosted(n: StatusBarNotification) = read(n)

    override fun onNotificationRemoved(n: StatusBarNotification) {
        if (n.packageName == MAPS && n.key == source) title = null
        if (n.packageName == BLITZER) CarMessage.camera(this, n.key, null)
    }

    override fun onListenerDisconnected() {
        current = null
        title = null
    }

    private fun warning(n: StatusBarNotification) {
        if (!DriveService.onAutobahn || !cameras(this) || n.notification.channelId?.startsWith("active-warning") != true) return
        val text = n.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val camera = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.let { Camera.parse(it, text) } ?: return
        if (CarScreen.connected(this)) CarMessage.camera(this, n.key, camera) // on the phone Blitzer.de shows it itself
    }

    private fun read(n: StatusBarNotification) {
        if (!DriveService.running) return
        if (n.packageName == BLITZER) return warning(n)
        if (n.packageName != MAPS || !n.isOngoing) return
        source = n.key
        val extras = n.notification.extras
        title = (extras.getCharSequence(Notification.EXTRA_TITLE) ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()
    }

    companion object {
        private const val MAPS = "com.google.android.apps.maps"
        const val BLITZER = "de.blitzer.plus"
        private var source: String? = null
        @Volatile private var current: Navigation? = null

        /** At the start of a drive, and again when the connection is missing. */
        fun listen(c: Context) {
            if (!allowed(c)) return
            // Does nothing when connected; undoes the disconnecting of version 1.1.0.
            requestRebind(ComponentName(c, Navigation::class.java))
            current?.readAll()
        }

        val connected get() = current != null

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
