package de.woitzik.autobahnfrei

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import de.woitzik.autobahnfrei.core.Announcement
import de.woitzik.autobahnfrei.core.DriveLog
import de.woitzik.autobahnfrei.core.Fix
import java.io.File
import java.io.PrintWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The diagnosis log, off by default. One file per drive, which can be replayed as a test, see [DriveLog]. Apart from
 * positions and announcements it holds what the app did and what it cost in battery and processor time.
 *
 * It is in the app's folder on the shared storage: other apps cannot read it, but it can be copied by USB with
 * `adb pull /sdcard/Android/data/de.woitzik.autobahnfrei/files/drives`.
 */
class Recorder private constructor(private val c: Context, file: File) {
    private val out = PrintWriter(file.bufferedWriter())
    private val last = HashMap<String, String>()
    private var flushed = 0L
    private var sampled = -SAMPLE_MS
    private val before = Thread.getDefaultUncaughtExceptionHandler()

    init {
        note("app", "${BuildConfig.VERSION_NAME} Android ${Build.VERSION.RELEASE} ${Build.MODEL}")
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            note("crash", e.stackTraceToString().replace("\n", " | "))
            synchronized(this) { out.flush() }
            before?.uncaughtException(t, e)
        }
    }

    @Synchronized fun fix(f: Fix) = out.println(DriveLog.line(f))
    @Synchronized fun said(a: Announcement) = out.println(DriveLog.line(System.currentTimeMillis(), a))

    /** Something happened. The same text for the same [what] is written once. */
    @Synchronized
    fun note(what: String, text: String?) {
        val t = text ?: "-"
        if (last.put(what, t) != t) out.println("E,${System.currentTimeMillis()},$what,${t.replace('\n', ' ')}")
    }

    /** Called with every tick; writes to the storage only once a minute. */
    @Synchronized
    fun tick() {
        val now = SystemClock.elapsedRealtime()
        if (now - sampled >= SAMPLE_MS) {
            sampled = now
            val b = c.getSystemService(BatteryManager::class.java)
            val state = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            fun extra(name: String) = state?.getIntExtra(name, -1)
            // The current is negative while the battery empties, also when plugged in. The limits show what the charger offers.
            note(
                "power",
                "battery=${b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}% charge=${b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)}uAh " +
                    "charging=${b.isCharging} now=${b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)}uA plug=${extra(BatteryManager.EXTRA_PLUGGED)} " +
                    "status=${extra(BatteryManager.EXTRA_STATUS)} max=${extra("max_charging_current")}uA maxvolt=${extra("max_charging_voltage")}uV " +
                    "temp=${extra(BatteryManager.EXTRA_TEMPERATURE)} volt=${extra(BatteryManager.EXTRA_VOLTAGE)} " +
                    "display=${c.getSystemService(PowerManager::class.java).isInteractive} cpu=${Process.getElapsedCpuTime()}ms up=${SystemClock.uptimeMillis()} real=$now",
            )
        }
        if (now - flushed < FLUSH_MS) return
        flushed = now
        out.flush()
    }

    @Synchronized
    fun close(why: String) {
        sampled = -SAMPLE_MS
        tick()
        note("end", why)
        out.close()
        Thread.setDefaultUncaughtExceptionHandler(before)
    }

    companion object {
        private const val FLUSH_MS = 60_000L
        private const val SAMPLE_MS = 60_000L
        private const val MAX_BYTES = 200_000_000L

        private fun prefs(c: Context) = c.getSharedPreferences("diagnosis", Context.MODE_PRIVATE)
        fun enabled(c: Context) = prefs(c).getBoolean("on", false)
        fun enable(c: Context, on: Boolean) = prefs(c).edit().putBoolean("on", on).apply()

        fun files(c: Context): List<File> = LogProvider.dir(c).listFiles().orEmpty().sortedBy { it.name }
        fun delete(c: Context) = files(c).forEach { it.delete() }

        /** Null when the log is off. The oldest drives go when there are too many. */
        fun open(c: Context): Recorder? {
            // Up to 1.0.1 every drive was recorded here without asking.
            File(c.filesDir, "drives").deleteRecursively()
            if (!enabled(c)) return null
            val all = files(c).toMutableList()
            var size = all.sumOf { it.length() }
            while (size > MAX_BYTES && all.isNotEmpty()) all.removeAt(0).let { size -= it.length(); it.delete() }
            val name = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".csv"
            return try {
                Recorder(c.applicationContext, File(LogProvider.dir(c), name))
            } catch (e: java.io.IOException) { // storage full or missing: the drive matters more
                android.util.Log.w(TAG, "no log: $e")
                null
            }
        }
    }
}
