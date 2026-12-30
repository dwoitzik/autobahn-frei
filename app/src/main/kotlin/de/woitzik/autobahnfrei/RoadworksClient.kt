package de.woitzik.autobahnfrei

import android.os.SystemClock
import android.util.Log
import de.woitzik.autobahnfrei.core.Overlay
import de.woitzik.autobahnfrei.core.RoadData
import de.woitzik.autobahnfrei.core.Roadwork
import org.json.JSONException
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.Executors

/**
 * Loads construction sites of the current Autobahn every ten minutes. Without network the last answer stays
 * valid; only the name of the Autobahn is sent, never a position. Call from one thread.
 */
class RoadworksClient {
    private val io = Executors.newSingleThreadExecutor()
    private var ref = ""
    private var next = 0L
    private var generation = 0
    private var answered = ""
    private var asked = 0L

    fun refresh(data: RoadData, wanted: String, post: (() -> Unit) -> Unit, use: (List<Overlay>) -> Unit) {
        val now = SystemClock.elapsedRealtime()
        if (wanted == ref && now < next) return
        if (wanted != ref) asked = now
        ref = wanted
        next = now + INTERVAL
        val mine = generation
        io.execute {
            try {
                val sites = Roadwork.parse(get("https://verkehr.autobahn.de/o/autobahn/${wanted.replace(" ", "")}/services/roadworks"))
                val found = Roadwork.overlays(data, wanted, sites, LocalDateTime.now(ZoneId.of("Europe/Berlin")))
                post { if (ref == wanted && generation == mine) { answered = wanted; use(found) } }
            } catch (e: IOException) {
                Log.w(TAG, "no construction sites: $e")
                post { if (ref == wanted) { answered = wanted; next = SystemClock.elapsedRealtime() + RETRY } }
            } catch (e: JSONException) {
                Log.w(TAG, "unexpected answer: $e")
            }
        }
    }

    private fun get(address: String): String {
        val con = URL(address).openConnection() as HttpURLConnection
        con.connectTimeout = 10_000
        con.readTimeout = 20_000
        try {
            if (con.responseCode != 200) throw IOException("HTTP ${con.responseCode}")
            return con.inputStream.bufferedReader().use { it.readText() }
        } finally {
            con.disconnect()
        }
    }

    /** Is it known whether [wanted] has construction sites? With a bad connection the answer is not awaited for long. */
    fun known(wanted: String) = answered == wanted || ref == wanted && SystemClock.elapsedRealtime() - asked > PATIENCE

    /** Forget everything, because positions refer to the road data in use. */
    fun reset() {
        ref = ""
        answered = ""
        generation++
    }

    fun close() = io.shutdownNow()

    private companion object {
        const val INTERVAL = 10 * 60_000L
        const val PATIENCE = 8_000L
        const val RETRY = 60_000L
    }
}
