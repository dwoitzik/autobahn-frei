package de.woitzik.autobahnfrei

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import de.woitzik.autobahnfrei.core.Tile
import kotlin.concurrent.thread

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var data: TextView
    private lateinit var toggle: Button
    private lateinit var car: Button
    private lateinit var mode: Button
    private lateinit var dnd: Button
    private lateinit var navigation: Button
    private lateinit var cameras: Button
    private lateinit var diagnosis: Button
    private lateinit var share: Button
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
        speaker = Speaker(this) { runOnUiThread { Toast.makeText(this, R.string.no_voice, Toast.LENGTH_LONG).show() } }
        status = text(24f)
        toggle = button(R.string.start) { if (DriveService.running) DriveService.stop(this) else begin() }
        toggle.minHeight = pad * 4
        button(R.string.test_voice) {
            handler.removeCallbacksAndMessages(DEMO)
            demo()
        }
        mode = button(R.string.mode, ::pickMode)
        button(R.string.voice, ::pickVoice)
        car = button(R.string.car, ::pickCar)
        dnd = button(R.string.dnd) { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }
        navigation = button(R.string.navigation_on, ::allowNavigation)
        cameras = button(R.string.cameras_on, ::allowCameras)
        diagnosis = button(R.string.diagnosis_on, ::pickDiagnosis)
        share = button(R.string.share, ::share)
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
        val version = RoadStore.version(this)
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

    private val modes = listOf(
        Triple(R.string.mode_tile, Display.TILE, false),
        Triple(R.string.mode_tile_voice, Display.TILE, true),
        Triple(R.string.mode_voice, Display.NONE, true),
    )

    private fun pickMode() {
        val now = modes.indexOfFirst { it.second == Display.get(this) && it.third == !Voices.silent(this) }
        AlertDialog.Builder(this).setTitle(R.string.mode)
            .setSingleChoiceItems(modes.map { getString(it.first) }.toTypedArray(), now) { dialog, i ->
                Display.set(this, modes[i].second)
                Voices.setSilent(this, !modes[i].third)
                CarMessage.clear(this)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Plays a short drive in the chosen mode, for trying it out on the car screen. */
    private fun demo() {
        fun later(ms: Long, action: () -> Unit) = handler.postDelayed(action, DEMO, ms)
        if (!Voices.silent(this)) sample(Voices.get(this))
        if (Display.get(this) == Display.NONE || !CarScreen.connected(this)) return
        for (km in 14 downTo 9) later((14 - km) * 4_000L) { CarMessage.demo(this, Tile("$km km Autobahn frei", "free_$km"), km < 12) }
        later(24_000) { CarMessage.demo(this, Tile("Noch 2 km frei, dann 120", "soon_120")) }
        later(34_000) { CarMessage.demo(this, null) }
    }

    private fun sample(voice: String) {
        val s = speaker ?: return
        s.interrupt()
        s.say("free_14", "Frei für 14 Kilometer", voice)
        s.say("soon_120", "Gleich 120", voice)
    }

    /** Tapping a voice plays it; it is kept only with "Übernehmen". */
    private fun pickVoice() {
        val own = listOf("clip:ruhig" to R.string.voice_calm, "clip:tief" to R.string.voice_deep, "clip:locker" to R.string.voice_casual)
            .map { (id, name) -> id to getString(name) }
        val phone = speaker?.phoneVoices().orEmpty().mapIndexed { i, name -> "tts:$name" to getString(R.string.voice_phone, i + 1) }
        val all = listOf(Voices.DEFAULT to getString(R.string.voice_default)) + own + phone
        var chosen = Voices.get(this)
        AlertDialog.Builder(this).setTitle(R.string.voice)
            .setSingleChoiceItems(all.map { it.second }.toTypedArray(), all.indexOfFirst { it.first == chosen }) { _, i ->
                chosen = all[i].first
                sample(chosen)
            }
            .setPositiveButton(R.string.use) { _, _ -> Voices.set(this, chosen) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCameras() {
        val installed = try { packageManager.getPackageInfo(Navigation.BLITZER, 0); true } catch (e: PackageManager.NameNotFoundException) { false }
        cameras.visibility = if (installed) View.VISIBLE else View.GONE
        cameras.setText(if (Navigation.allowed(this) && Navigation.cameras(this)) R.string.cameras_off else R.string.cameras_on)
    }

    private fun allowCameras() {
        if (Navigation.cameras(this) && Navigation.allowed(this)) {
            Navigation.setCameras(this, false)
            return showCameras()
        }
        AlertDialog.Builder(this).setTitle(R.string.cameras_on).setMessage(R.string.cameras_why)
            .setPositiveButton(R.string.cameras_yes) { _, _ ->
                Navigation.setCameras(this, true)
                if (!Navigation.allowed(this)) startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                showCameras()
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun allowNavigation() {
        val settings = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        if (Navigation.allowed(this)) return startActivity(settings)
        AlertDialog.Builder(this).setTitle(R.string.navigation_on).setMessage(R.string.navigation_why)
            .setPositiveButton(R.string.next) { _, _ -> startActivity(settings) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun showCar() {
        car.text = Car.name(this)?.let { getString(R.string.car_is, it) } ?: getString(R.string.car)
    }

    private fun showDiagnosis() {
        diagnosis.setText(if (Recorder.enabled(this)) R.string.diagnosis_off else R.string.diagnosis_on)
        share.visibility = if (Recorder.files(this).isEmpty()) View.GONE else View.VISIBLE
    }

    private fun pickDiagnosis() {
        val on = Recorder.enabled(this)
        AlertDialog.Builder(this).setTitle(R.string.diagnosis).setMessage(R.string.diagnosis_why)
            .setPositiveButton(if (on) R.string.turn_off else R.string.turn_on) { _, _ -> Recorder.enable(this, !on); showDiagnosis() }
            .setNeutralButton(R.string.diagnosis_delete) { _, _ -> Recorder.delete(this); showDiagnosis() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun share() {
        val f = LogProvider.latest(this) ?: return Toast.makeText(this, R.string.no_drive, Toast.LENGTH_LONG).show()
        val send = Intent(Intent.ACTION_SEND).setType("text/csv").putExtra(Intent.EXTRA_STREAM, LogProvider.uri(f))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, null))
    }

    private val refresher = Runnable(::refresh)

    private fun refresh() {
        status.text = DriveService.status ?: getString(R.string.stopped)
        toggle.setText(if (DriveService.running) R.string.stop else R.string.start)
        mode.text = getString(R.string.mode_is, getString(modes.find { it.second == Display.get(this) && it.third == !Voices.silent(this) }?.first ?: R.string.is_muted))
        handler.postDelayed(refresher, 500)
    }

    override fun onResume() {
        super.onResume()
        showCameras()
        navigation.setText(if (Navigation.allowed(this)) R.string.navigation_off else R.string.navigation_on)
        dnd.visibility = if (getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted) View.GONE else View.VISIBLE
        showCar()
        showDiagnosis()
        refresh()
    }

    override fun onPause() {
        handler.removeCallbacks(refresher)
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        CarMessage.demo(this, null)
        speaker?.close()
        super.onDestroy()
    }

    private companion object {
        const val START = 1
        val DEMO = Any()
        const val BLUETOOTH = 2
        const val BACKGROUND = 3
    }
}
