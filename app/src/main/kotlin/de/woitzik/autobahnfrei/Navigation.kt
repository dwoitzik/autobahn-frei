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
    /** Only during a drive: otherwise Android would wake this app for every notification of the phone. */
    override fun onListenerConnected() {
        current = this
        if (DriveService.running) return activeNotifications.orEmpty().forEach(::read)
        // After a restart Android connects even a listener it has marked as unbound, and then ignores requestUnbind():
        // this object would stay connected but deaf, also during the next drive. So clear the mark first.
        requestRebind(ComponentName(this, Navigation::class.java))
        requestUnbind()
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
        if (n.packageName == BLITZER) return warning(n)
        if (n.packageName != MAPS || !n.isOngoing) return
        source = n.key
        title = n.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    }

    companion object {
        private const val MAPS = "com.google.android.apps.maps"
        const val BLITZER = "de.blitzer.plus"
        private var source: String? = null
        private var current: Navigation? = null

        fun listen(c: Context, on: Boolean) {
            if (!allowed(c)) return
            if (on) requestRebind(ComponentName(c, Navigation::class.java))
            else try { current?.requestUnbind() } catch (e: RuntimeException) { android.util.Log.w(TAG, "listener: $e") }
        }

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
