package de.woitzik.autobahnfrei

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var data: TextView
    private lateinit var toggle: Button
    private var speaker: Speaker? = null
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val pad = (24 * resources.displayMetrics.density).toInt()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
        }
        fun text(size: Float) = TextView(this).apply { textSize = size; gravity = Gravity.CENTER; setPadding(0, pad / 2, 0, pad / 2); box.addView(this) }
        fun button(label: Int, action: () -> Unit) = Button(this).apply { setText(label); setOnClickListener { action() }; box.addView(this, -1, -2) }
        status = text(24f)
        toggle = button(R.string.start) { if (DriveService.running) DriveService.stop(this) else begin() }
        toggle.minHeight = pad * 4
        button(R.string.test_voice) {
            val s = speaker ?: Speaker(this) { runOnUiThread { Toast.makeText(this, R.string.no_voice, Toast.LENGTH_LONG).show() } }.also { speaker = it }
            s.say("Frei für 14 Kilometer")
        }
        button(R.string.share, ::share)
        text(14f).setText(R.string.hint)
        data = text(12f)
        if (Build.VERSION.SDK_INT >= 30) box.setOnApplyWindowInsetsListener { v, i ->
            val b = i.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(pad + b.left, pad + b.top, pad + b.right, pad + b.bottom)
            i
        }
        setContentView(box)
        thread { showVersion() }
    }

    private fun showVersion() {
        val version = RoadStore.load(this).version
        runOnUiThread { data.text = getString(R.string.data, "%02d.%02d.%d".format(version % 100, version / 100 % 100, version / 10000)) }
    }

    override fun onStart() {
        super.onStart()
        RoadStore.check(this) { fresh -> if (fresh) showVersion() }
    }

    private fun begin() {
        val need = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) DriveService.start(this)
        else requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) DriveService.start(this)
        else Toast.makeText(this, R.string.need_location, Toast.LENGTH_LONG).show()
    }

    private fun share() {
        val f = LogProvider.latest(this) ?: return Toast.makeText(this, R.string.no_drive, Toast.LENGTH_LONG).show()
        val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, LogProvider.uri(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    private fun refresh() {
        status.text = DriveService.status ?: getString(R.string.stopped)
        toggle.setText(if (DriveService.running) R.string.stop else R.string.start)
        handler.postDelayed(::refresh, 500)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onPause() {
        handler.removeCallbacksAndMessages(null)
        super.onPause()
    }

    override fun onDestroy() {
        speaker?.close()
        super.onDestroy()
    }
}
