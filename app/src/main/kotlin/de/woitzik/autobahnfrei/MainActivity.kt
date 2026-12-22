package de.woitzik.autobahnfrei

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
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
    private lateinit var car: Button
    private lateinit var mute: Button
    private var asked = false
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
        mute = button(R.string.mute) { DriveService.mute(this) }
        button(R.string.test_voice) {
            val s = speaker ?: Speaker(this) { runOnUiThread { Toast.makeText(this, R.string.no_voice, Toast.LENGTH_LONG).show() } }.also { speaker = it }
            s.say("Frei für 14 Kilometer")
        }
        car = button(R.string.car, ::pickCar)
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
        // Opening the app is enough to start; ask for the permissions only once per launch.
        if (!DriveService.running && (granted(Manifest.permission.ACCESS_FINE_LOCATION) || !asked)) {
            asked = true
            begin()
        }
    }

    private fun begin() {
        val need = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.ACCESS_COARSE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (need.all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) DriveService.start(this)
        else requestPermissions(need.toTypedArray(), START)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        if (code == BACKGROUND) return
        if (code == BLUETOOTH) {
            if (granted(Manifest.permission.BLUETOOTH_CONNECT)) pickCar()
            return
        }
        if (granted(Manifest.permission.ACCESS_FINE_LOCATION)) DriveService.start(this)
        else Toast.makeText(this, R.string.need_location, Toast.LENGTH_LONG).show()
    }

    private fun granted(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun pickCar() {
        if (Build.VERSION.SDK_INT >= 31 && !granted(Manifest.permission.BLUETOOTH_CONNECT))
            return requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), BLUETOOTH)
        @SuppressLint("MissingPermission") // checked above
        val devices = getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .map { it.address to (it.name ?: it.address) }.sortedBy { it.second.lowercase() }
        if (devices.isEmpty()) return Toast.makeText(this, R.string.car_unpaired, Toast.LENGTH_LONG).show()
        val names = devices.map { it.second } + getString(R.string.car_none)
        AlertDialog.Builder(this).setTitle(R.string.car_pick).setItems(names.toTypedArray()) { _, i ->
            val d = devices.getOrNull(i)
            Car.set(this, d?.first, d?.second)
            showCar()
            if (d != null && !granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION)) AlertDialog.Builder(this)
                .setMessage(R.string.car_always)
                .setPositiveButton(R.string.next) { _, _ -> requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), BACKGROUND) }
                .show()
        }.show()
    }

    private fun showCar() {
        car.text = Car.name(this)?.let { getString(R.string.car_is, it) } ?: getString(R.string.car)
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
        mute.isEnabled = DriveService.running
        mute.setText(if (DriveService.running && DriveService.muted) R.string.unmute else R.string.mute)
        handler.postDelayed(::refresh, 500)
    }

    override fun onResume() {
        super.onResume()
        showCar()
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

    private companion object {
        const val START = 1
        const val BLUETOOTH = 2
        const val BACKGROUND = 3
    }
}
