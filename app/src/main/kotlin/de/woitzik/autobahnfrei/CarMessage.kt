package de.woitzik.autobahnfrei

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Person
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Icon
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import de.woitzik.autobahnfrei.core.Camera
import de.woitzik.autobahnfrei.core.Cameras
import de.woitzik.autobahnfrei.core.Tile

/**
 * A tile on the Android Auto screen next to map and music. Android Auto shows notifications of other apps only when
 * they look like a message, which needs a reply and a "read" action; both just close the tile.
 *
 * A message of high importance drops a banner over the map for 8 seconds. One of normal importance changes the tile
 * silently, but only after one banner since the car was connected. That one comes with the first tile of a drive.
 * Tested with Android Auto 18.3.
 */
object CarMessage {
    private const val ID = 3
    private const val CHANNEL = "tile"
    private const val BANNER = "popup"
    private const val RAINBOW = "free_rainbow"
    private const val HOUR = 3_600_000L
    private const val BRIEF_MS = 20_000L
    private const val BANNER_MS = 9_000L
    private const val TIMEOUT_MS = 15 * 60_000L // if this app dies
    private const val RENEW_MS = 45_000L // Android Auto drops messages after about two minutes
    private const val FRAME_MS = 2_000L
    private const val HUES = 6
    private val main = Handler(Looper.getMainLooper())

    private val cameras = Cameras()
    private var free: Tile? = null
    private var brief: Tile? = null
    private var demo = false
    private var fast = false
    private var opened = false // the one banner of this connection was shown
    private var closed = false // the driver closed the tile of this stretch
    private var stretch: String? = null // changes with the limit, not with the distance

    private var shown: Tile? = null
    private var shownAt = 0L
    private var frame = 0

    /** The current stretch, null when it is over. Called with every position. */
    @Synchronized
    fun free(c: Context, tile: Tile?, fast: Boolean = false) {
        if (demo) return
        val kind = tile?.let { if (it.free) "free" else it.key }
        if (kind != stretch) closed = false
        stretch = kind
        free = tile
        this.fast = fast
        draw(c)
    }

    /** Something without a stretch, for a short time. */
    @Synchronized
    fun brief(c: Context, tile: Tile) {
        brief = tile
        main.postDelayed({ synchronized(this) { if (brief === tile) { brief = null; draw(c) } } }, BRIEF_MS)
        draw(c)
    }

    /** Fixed examples for the test button; null ends it. */
    @Synchronized
    fun demo(c: Context, tile: Tile?, fast: Boolean = false) {
        demo = tile != null
        closed = false
        free = tile
        this.fast = fast
        draw(c)
    }

    @Synchronized
    fun camera(c: Context, id: String, camera: Camera?) {
        cameras.report(id, camera)
        draw(c)
    }

    /** The driver closed the tile. */
    @Synchronized
    fun close(c: Context) {
        val camera = cameras.nearest
        if (camera != null) cameras.dismiss() else closed = true
        brief = null
        draw(c)
    }

    /** Nothing is left on the car screen. */
    @Synchronized
    fun clear(c: Context) {
        cameras.clear()
        free = null
        brief = null
        demo = false
        closed = false
        draw(c)
    }

    /** Called while the car screen is connected, and once when it is gone. */
    @Synchronized
    fun connected(c: Context, on: Boolean) {
        if (on) return
        opened = false
        clear(c)
    }

    private fun draw(c: Context) {
        val now = System.currentTimeMillis()
        val camera = cameras.nearest
        val stretch = free.takeIf { !closed }
        val tile = when {
            camera != null -> Tile(camera.text, "camera_${camera.limit ?: ""}")
            stretch != null && fast && stretch.key.startsWith("free_") -> Tile(stretch.text, RAINBOW)
            else -> stretch ?: brief
        }
        if (tile == null) {
            val old = shown ?: return
            shown = null
            // The tile outlives a mere cancel. Android Auto drops it when the message turns old.
            post(c, old, now - HOUR)
            main.postDelayed({ manager(c).cancel(ID) }, ID, 3000)
            return
        }
        val age = now - shownAt
        if (tile == shown && age < (if (tile.key == RAINBOW) FRAME_MS else RENEW_MS)) return
        if (!opened && blocked(c)) return // the banner would be lost, and with it every tile of this connection
        main.removeCallbacksAndMessages(ID)
        shown = tile
        shownAt = now
        frame++
        post(c, tile, now, !opened)
        if (opened) return
        opened = true
        // The tile appears with the first silent message after the banner.
        main.postDelayed({ synchronized(this) { shownAt = 0; draw(c) } }, BANNER_MS)
    }

    private fun blocked(c: Context) = manager(c).run {
        !isNotificationPolicyAccessGranted && currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)

    private fun post(c: Context, tile: Tile, at: Long, banner: Boolean = false) {
        val manager = manager(c)
        val through = manager.isNotificationPolicyAccessGranted
        // Whether a channel passes "do not disturb" is fixed when it is created, so there is one for each case.
        val id = (if (banner) BANNER else CHANNEL) + if (through) "_dnd" else ""
        val channel = NotificationChannel(id, c.getString(if (banner) R.string.banner_channel else R.string.tile_channel),
            if (banner) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        channel.enableVibration(false)
        channel.setBypassDnd(through)
        manager.createNotificationChannel(channel)
        for (old in listOf("message", "message_dnd") + listOf(BANNER, CHANNEL).map { if (through) it else it + "_dnd" }) manager.deleteNotificationChannel(old)
        val done = Intent(c, DriveService::class.java).setAction(DriveService.READ)
        val read = PendingIntent.getService(c, 4, done, PendingIntent.FLAG_IMMUTABLE)
        val answer = PendingIntent.getService(c, 5, done, PendingIntent.FLAG_MUTABLE)
        // Android Auto hides the text of a message until it is read out, but shows name and picture of the sender.
        val app = Person.Builder().setName(tile.text).setIcon(Icon.createWithBitmap(sign(tile.key))).setKey("app").setImportant(true).build()
        // Same key as NotificationCompat.Action.setShowsUserInterface(false); Android Auto ignores the message without it.
        val background = Bundle().apply { putBoolean("android.support.action.showsUserInterface", false) }
        manager.notify(
            ID,
            Notification.Builder(c, id)
                .setSmallIcon(R.drawable.ic_drive)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setStyle(Notification.MessagingStyle(Person.Builder().setName("Ich").build()).addMessage(tile.text, at, app))
                .setOnlyAlertOnce(true)
                .setDeleteIntent(read)
                .setTimeoutAfter(TIMEOUT_MS)
                .addAction(
                    Notification.Action.Builder(null, c.getString(R.string.reply), answer)
                        .setSemanticAction(Notification.Action.SEMANTIC_ACTION_REPLY).addExtras(background)
                        .addRemoteInput(RemoteInput.Builder("reply").build()).build(),
                )
                .addAction(
                    Notification.Action.Builder(null, c.getString(R.string.read), read)
                        .setSemanticAction(Notification.Action.SEMANTIC_ACTION_MARK_AS_READ).addExtras(background).build(),
                )
                .build(),
        )
    }

    /** The road sign that belongs to an announcement: end of all limits, a speed limit, or a warning. */
    private fun sign(key: String): Bitmap {
        val size = 192f
        val m = size / 2
        val bitmap = Bitmap.createBitmap(size.toInt(), size.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        fun disc(color: Int, r: Float) { paint.color = color; canvas.drawCircle(m, m, r, paint) }
        if (key.startsWith("free_")) {
            disc(Color.BLACK, m)
            if (key == RAINBOW) {
                val colors = IntArray(HUES + 1) { Color.HSVToColor(floatArrayOf((it + frame) % HUES * 360f / HUES, 0.75f, 1f)) }
                paint.shader = SweepGradient(m, m, colors, null)
                canvas.drawCircle(m, m, m - 6, paint)
                paint.shader = null
            } else {
                disc(Color.WHITE, m - 6)
            }
            canvas.clipPath(Path().apply { addCircle(m, m, m - 6, Path.Direction.CW) })
            paint.color = Color.BLACK
            paint.strokeWidth = 9f
            for (i in -2..2) canvas.drawLine(i * 18f, size + i * 18f, size + i * 18f, i * 18f, paint)
        } else {
            disc(Color.rgb(200, 16, 30), m)
            disc(Color.WHITE, m * 0.78f)
            val camera = key.startsWith("camera_")
            val label = key.substringAfter('_').toIntOrNull()?.toString() ?: if (camera) "" else "!"
            paint.color = Color.BLACK
            var middle = m
            if (camera) {
                // The limit with a camera below. The lower right corner is covered by the icon of the app.
                val x = if (label.isEmpty()) m else m - 12
                val y = if (label.isEmpty()) m else m + 30
                canvas.drawRoundRect(x - 34, y - 18, x + 34, y + 24, 8f, 8f, paint)
                canvas.drawRect(x - 13, y - 27, x + 13, y - 16, paint)
                paint.color = Color.WHITE
                canvas.drawCircle(x, y + 3, 15f, paint)
                paint.color = Color.BLACK
                canvas.drawCircle(x, y + 3, 9f, paint)
                middle = m - 32
            }
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textAlign = Paint.Align.CENTER
            paint.textSize = if (camera) 60f else if (label.length > 2) 74f else 92f
            canvas.drawText(label, m, middle - (paint.ascent() + paint.descent()) / 2, paint)
        }
        return bitmap
    }
}
