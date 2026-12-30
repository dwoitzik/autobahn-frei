package de.woitzik.autobahnfrei

import android.content.Context
import android.util.Log
import de.woitzik.autobahnfrei.core.RoadData
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Road data: the bundled file, or a newer one that was downloaded and checked. */
object RoadStore {
    private const val MAX_BYTES = 40_000_000L

    private fun file(c: Context) = File(c.filesDir, "roads.bin")

    fun load(c: Context): RoadData {
        val f = file(c)
        try {
            if (f.exists() && version(c) != bundled(c)) return f.inputStream().use(RoadData::read)
        } catch (e: IOException) {
            Log.w(TAG, "downloaded data unusable", e)
        }
        f.delete()
        return c.assets.open("roads.bin").use(RoadData::read)
    }

    private fun bundled(c: Context) = c.assets.open("roads.bin").use(RoadData::version)

    /** The version [load] would use, without reading everything. */
    fun version(c: Context): Int = try {
        maxOf(bundled(c), file(c).takeIf { it.exists() }?.inputStream()?.use(RoadData::version) ?: 0)
    } catch (e: IOException) {
        bundled(c)
    }

    /** Set when newer data was stored; a running drive then switches over. */
    @Volatile var stored = 0; private set
    private val updating = AtomicBoolean()

    /** Looks for newer data in the background. Called whenever the app or a drive starts. */
    fun check(c: Context, done: (Boolean) -> Unit = {}) {
        if (!updating.compareAndSet(false, true)) return
        val app = c.applicationContext
        thread(name = "update") {
            val fresh = try {
                update(app)
            } catch (e: IOException) {
                Log.w(TAG, "update failed: $e")
                false
            } finally {
                updating.set(false)
            }
            Log.i(TAG, "road data updated: $fresh")
            done(fresh)
        }
    }

    /** Replaces the data only when the new file is complete, newer, and not suspiciously small. */
    private fun update(c: Context, address: String = BuildConfig.DATA_URL): Boolean {
        if (address.isEmpty()) return false
        val part = File(c.filesDir, "roads.part")
        val prefs = c.getSharedPreferences("update", Context.MODE_PRIVATE)
        var tag: String? = null
        try {
            val con = URL(address).openConnection() as HttpURLConnection
            con.connectTimeout = 15_000
            con.readTimeout = 30_000
            prefs.getString("etag", null)?.let { con.setRequestProperty("If-None-Match", it) }
            try {
                if (con.responseCode == 304) return false
                tag = con.getHeaderField("ETag")
                if (con.responseCode != 200) throw IOException("HTTP ${con.responseCode}")
                con.inputStream.use { i ->
                    part.outputStream().use { o ->
                        val buffer = ByteArray(1 shl 16)
                        var total = 0L
                        while (true) {
                            val n = i.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BYTES) throw IOException("file too large")
                            o.write(buffer, 0, n)
                        }
                    }
                }
            } finally {
                con.disconnect()
            }
            val fresh = part.inputStream().use(RoadData::read)
            val current = load(c)
            // The same day with another ETag is a correction.
            if (fresh.version < current.version) {
                prefs.edit().putString("etag", tag).apply()
                return false
            }
            if (fresh.chains.sumOf { it.length.toLong() } < current.chains.sumOf { it.length.toLong() } * 0.9)
                throw IOException("new data covers less road than the current data")
            if (!part.renameTo(file(c))) throw IOException("cannot replace data")
            prefs.edit().putString("etag", tag).apply()
            stored++
            return true
        } finally {
            part.delete()
        }
    }
}
