package de.woitzik.autobahnfrei

import android.content.Context
import android.net.Uri
import android.os.SystemClock

/** Asks Android Auto whether the phone is shown on a car screen. Same source as CarConnection in androidx.car.app. */
object CarScreen {
    private const val COLUMN = "CarConnectionState"
    private val state = Uri.parse("content://androidx.car.app.connection")

    private const val FRESH_MS = 3_000L
    private var asked = -FRESH_MS
    private var answer = false

    @Synchronized
    fun connected(c: Context): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - asked >= FRESH_MS) {
            answer = ask(c)
            asked = now
        }
        return answer
    }

    private fun ask(c: Context): Boolean = try {
        c.contentResolver.query(state, arrayOf(COLUMN), null, null, null)?.use {
            val i = it.getColumnIndex(COLUMN)
            i >= 0 && it.moveToNext() && it.getInt(i) != 0
        } ?: false
    } catch (e: RuntimeException) { // Android Auto is missing or being updated
        false
    }
}
