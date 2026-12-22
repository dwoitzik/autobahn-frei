package de.woitzik.autobahnfrei

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.location.LocationRequest
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import de.woitzik.autobahnfrei.core.DriveLog
import de.woitzik.autobahnfrei.core.Engine
import de.woitzik.autobahnfrei.core.Fix
import de.woitzik.autobahnfrei.core.Kind
import de.woitzik.autobahnfrei.core.Matcher
import de.woitzik.autobahnfrei.core.RoadData
import java.io.File
import java.io.Writer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

const val TAG = "AutobahnFrei"

/** Runs during a drive, also with the display off. All work happens on one background thread. */
class DriveService : Service(), LocationListener {
    private val thread = HandlerThread("drive")
    private lateinit var handler: Handler
    private lateinit var speaker: Speaker
    private lateinit var wake: PowerManager.WakeLock
    private var engine: Engine? = null
    private var log: Writer? = null
    private var shown = ""
    private var loaded = 0
    private var visible = 0
    private var lastGood = -10_000L
    private var lastMoved = SystemClock.elapsedRealtime()
    private var data: RoadData? = null
    private val sites = RoadworksClient()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        thread.start()
        handler = Handler(thread.looper)
        speaker = Speaker(this) { handler.post { show(getString(R.string.no_voice)) } }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "autobahnfrei:drive")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == MUTE) {
            if (running) handler.post { muted = !muted; show(shown, true) } else stopSelf()
            return START_NOT_STICKY
        }
        // Normal importance keeps it out of the collapsed silent section; it still makes no sound.
        val channel = NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        getSystemService(NotificationManager::class.java).run {
            createNotificationChannel(channel)
            deleteNotificationChannel("drive")
        }
        val note = notification(getString(R.string.waiting_gps))
        startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (!running) {
            running = true
            muted = false
            handler.post(::begin)
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission", "WakelockTimeout") // checked in onStartCommand; released in onDestroy
    private fun begin() {
        wake.acquire()
        show(getString(R.string.waiting_gps))
        val file = File(LogProvider.dir(this), SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()) + ".csv")
        log = file.bufferedWriter()
        RoadStore.check(this)
        useStoredData()
        val manager = getSystemService(LocationManager::class.java)
        // The fused provider also uses Wi-Fi and motion sensors: it starts faster and bridges short gaps.
        val fused = Build.VERSION.SDK_INT >= 31 && manager.hasProvider(LocationManager.FUSED_PROVIDER)
        if (fused) {
            val request = LocationRequest.Builder(1000).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
            manager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, { handler.post(it) }, this)
        } else {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0f, this, thread.looper)
        }
        manager.registerGnssStatusCallback(satellites, handler)
        waiting()
        handler.postDelayed(::tick, 1000)
    }

    private val satellites = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            visible = (0 until s.satelliteCount).count { s.getCn0DbHz(it) > 0 }
        }
    }

    /** Shown until there is a usable position. */
    private fun waiting() = show(
        if (visible == 0) getString(R.string.no_satellites) else resources.getQuantityString(R.plurals.satellites, visible, visible),
    )

    private fun useStoredData() {
        loaded = RoadStore.stored
        val roads = RoadStore.load(this)
        data = roads
        sites.reset()
        engine = Engine(roads) { a ->
            Log.i(TAG, "say: ${a.text}")
            log?.write(DriveLog.line(System.currentTimeMillis(), a) + "\n")
            if (!muted) speaker.say(a.text)
        }
        Log.i(TAG, "using road data ${roads.version}")
    }

    private fun tick() {
        // New data arrived during the drive: switch as soon as the car is not on an Autobahn.
        if (loaded != RoadStore.stored && engine?.chain == null) useStoredData()
        engine?.tick(System.currentTimeMillis())
        val now = SystemClock.elapsedRealtime()
        if (now - lastGood > 10_000) waiting()
        if (now - lastMoved > IDLE_MS) {
            Log.i(TAG, "stopped after an hour without driving")
            return stopSelf()
        }
        log?.flush()
        handler.postDelayed(::tick, 1000)
    }

    override fun onLocationChanged(l: Location) {
        val e = engine ?: return
        val fix = Fix(
            System.currentTimeMillis(), l.latitude, l.longitude, l.speed.toDouble(),
            // Some receivers report exactly 0 instead of "unknown"; the course then comes from the positions.
            if (l.hasBearing() && l.bearing != 0f) l.bearing.toDouble() else null, if (l.hasAccuracy()) l.accuracy.toDouble() else 20.0,
        )
        log?.write(DriveLog.line(fix) + "\n")
        e.update(fix)
        if (fix.accuracy > Matcher.MAX_ACCURACY) return
        lastGood = SystemClock.elapsedRealtime()
        if (fix.speed > 5) lastMoved = lastGood
        val c = e.chain
        if (c != null) data?.let { d ->
            sites.refresh(d, c.ref, { handler.post(it) }) { found ->
                Log.i(TAG, "${c.ref}: ${found.size} active construction sites")
                engine?.setOverlays(found)
            }
        }
        val s = e.section()
        show(
            if (c == null || s == null) getString(R.string.off_road)
            else "${c.ref} ${c.direction}: " + when (s.kind) {
                Kind.FREE -> "frei, noch ${((s.end - e.metre) / 1000).toInt()} km"
                Kind.DYNAMIC -> "dynamisch"
                Kind.UNKNOWN -> "unbekannt"
                else -> if (s.limit > 0) "${s.limit}" else "Tempolimit"
            },
        )
    }

    override fun onProviderEnabled(provider: String) = Unit
    override fun onProviderDisabled(provider: String) = Unit
    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit

    private fun show(text: String, force: Boolean = false) {
        if (text == shown && !force) return
        shown = text
        status = text
        getSystemService(NotificationManager::class.java).notify(NOTE, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val mute = PendingIntent.getService(this, 3, Intent(this, DriveService::class.java).setAction(MUTE), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DriveService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_drive)
            .setContentTitle(text)
            .setContentText(getString(if (muted) R.string.is_muted else R.string.is_on))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .addAction(Notification.Action.Builder(null, getString(if (muted) R.string.unmute else R.string.mute), mute).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.quit), stop).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    override fun onDestroy() {
        getSystemService(LocationManager::class.java).run {
            removeUpdates(this@DriveService)
            unregisterGnssStatusCallback(satellites)
        }
        handler.removeCallbacksAndMessages(null)
        handler.post {
            log?.close()
            log = null
            if (wake.isHeld) wake.release()
        }
        thread.quitSafely()
        sites.close()
        speaker.close()
        running = false
        status = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "running"
        private const val NOTE = 1
        private const val IDLE_MS = 60 * 60_000L
        const val STOP = "stop"
        const val MUTE = "mute"
        @Volatile var muted = false; private set
        @Volatile var running = false; private set
        @Volatile var status: String? = null; private set

        fun start(c: Context) = c.startForegroundService(Intent(c, DriveService::class.java))
        fun mute(c: Context) = c.startService(Intent(c, DriveService::class.java).setAction(MUTE))
        fun stop(c: Context) = c.stopService(Intent(c, DriveService::class.java))
    }
}
