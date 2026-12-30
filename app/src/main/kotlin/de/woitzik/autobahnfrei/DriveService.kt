package de.woitzik.autobahnfrei

import android.Manifest
import android.annotation.SuppressLint
import android.app.ActivityManager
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
import de.woitzik.autobahnfrei.core.Announcement
import de.woitzik.autobahnfrei.core.Chain
import de.woitzik.autobahnfrei.core.Engine
import de.woitzik.autobahnfrei.core.Fix
import de.woitzik.autobahnfrei.core.Kind
import de.woitzik.autobahnfrei.core.Matcher
import de.woitzik.autobahnfrei.core.RoadData
import de.woitzik.autobahnfrei.core.Route
import de.woitzik.autobahnfrei.core.Tile

const val TAG = "AutobahnFrei"

/** Runs during a drive, also with the display off. All work happens on one background thread. */
class DriveService : Service(), LocationListener {
    private val thread = HandlerThread("drive")
    private lateinit var handler: Handler
    private lateinit var speaker: Speaker
    private lateinit var wake: PowerManager.WakeLock
    private var engine: Engine? = null
    private var log: Recorder? = null
    private var interval = 0L // between two positions, in ms
    private var searching = false
    private var listenedAt = SystemClock.elapsedRealtime()
    private var ending = "stopped by the user"
    private var shown = ""
    private var loaded = 0
    private var visible = 0
    private var lastGood = -10_000L
    private var lastMoved = SystemClock.elapsedRealtime()
    private var lastScreen = 0L // when Android Auto was last connected during this drive
    private var fast = false
    private var route: String? = null
    private var routeChain: Chain? = null
    private var exitSeen = -ROUTE_GONE_MS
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
        if (intent?.action == STOP) {
            closeApp()
            return START_NOT_STICKY
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == READ) {
            CarMessage.close(this)
            if (!running) stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == MUTE) {
            Voices.setSilent(this, !Voices.silent(this))
            if (running) handler.post { speaker.interrupt(); show(shown, true) } else stopSelf()
            return START_NOT_STICKY
        }
        // Normal importance keeps it out of the collapsed silent section; it still makes no sound.
        val channel = NotificationChannel(CHANNEL, getString(R.string.channel), NotificationManager.IMPORTANCE_DEFAULT)
        channel.setSound(null, null)
        channel.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        getSystemService(NotificationManager::class.java).run {
            createNotificationChannel(channel)
            // Away from the Autobahn: no icon in the status bar, folded up at the end of the list.
            createNotificationChannel(NotificationChannel(QUIET, getString(R.string.quiet_channel), NotificationManager.IMPORTANCE_MIN))
            deleteNotificationChannel("drive")
        }
        val note = notification(getString(R.string.waiting_gps))
        startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        if (!running) {
            running = true
            handler.post(::begin)
        }
        return START_NOT_STICKY
    }

    private fun begin() {
        show(getString(R.string.waiting_gps))
        log = Recorder.open(this)
        Navigation.listen(this)
        RoadStore.check(this)
        useStoredData()
        locate(1000)
        waiting()
        handler.postDelayed(::tick, 1000)
    }

    /**
     * Asks for a position every [ms]. Far from any Autobahn this is seldom, and the phone may sleep in between.
     */
    @SuppressLint("MissingPermission", "WakelockTimeout") // checked in onStartCommand; released in onDestroy
    private fun locate(ms: Long) {
        if (ms == interval) return
        interval = ms
        log?.note("interval", "$ms")
        if (ms <= 1000) { if (!wake.isHeld) wake.acquire() } else if (wake.isHeld) wake.release()
        val manager = getSystemService(LocationManager::class.java)
        // The fused provider also uses Wi-Fi and motion sensors: it starts faster and bridges short gaps.
        val fused = Build.VERSION.SDK_INT >= 31 && manager.hasProvider(LocationManager.FUSED_PROVIDER)
        if (fused) {
            val request = LocationRequest.Builder(ms).setQuality(LocationRequest.QUALITY_HIGH_ACCURACY).build()
            manager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, { handler.post(it) }, this)
        } else {
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, ms, 0f, this, thread.looper)
        }
    }

    /** At 250 km/h the next position still comes before the Autobahn does. */
    private fun pace(f: Fix, onChain: Boolean): Long {
        val away = if (onChain) 0.0 else data?.away(f.lat, f.lon) ?: 0.0
        val standing = !onChain && SystemClock.elapsedRealtime() - lastMoved > STANDING_MS
        return when {
            away >= 6200 -> 60_000
            away >= 4100 -> 30_000
            away >= 2700 || standing -> 10_000
            else -> 1000
        }
    }

    private val satellites = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(s: GnssStatus) {
            visible = (0 until s.satelliteCount).count { s.getCn0DbHz(it) > 0 }
        }
    }

    /** Shown until there is a usable position. */
    @SuppressLint("MissingPermission") // checked in onStartCommand
    private fun waiting() {
        if (!searching) getSystemService(LocationManager::class.java).registerGnssStatusCallback(satellites, handler)
        searching = true
        show(if (visible == 0) getString(R.string.no_satellites) else resources.getQuantityString(R.plurals.satellites, visible, visible))
    }

    private fun found() {
        if (searching) getSystemService(LocationManager::class.java).unregisterGnssStatusCallback(satellites)
        searching = false
        visible = 0
    }

    private fun useStoredData() {
        loaded = RoadStore.stored
        val roads = RoadStore.load(this)
        data = roads
        sites.reset()
        engine = Engine(roads) { a ->
            Log.i(TAG, "say: ${a.text}")
            log?.said(a)
            if (!Voices.silent(this) && a !is Announcement.Leaving) speaker.say(a.key, a.text)
            // Without a car screen the running notification already shows the distance.
            if (engine?.tile() == null && onScreen()) CarMessage.brief(this, Tile(a.text, a.key))
        }
        engine?.ready = { sites.known(it.ref) }
        Log.i(TAG, "using road data ${roads.version}")
        log?.note("data", "${roads.version}")
    }

    private fun tick() {
        // New data arrived during the drive: switch as soon as the car is not on an Autobahn.
        if (loaded != RoadStore.stored && engine?.chain == null) useStoredData()
        engine?.tick(System.currentTimeMillis())
        val now = SystemClock.elapsedRealtime()
        if (!Navigation.connected && now - listenedAt > LISTEN_MS) {
            listenedAt = now
            Navigation.listen(this)
        }
        if (now - lastGood > 10_000 + 2 * interval) waiting()
        CarMessage.connected(this, onScreen())
        // Without a position the distance would stay as it was.
        val tile = if (onScreen() && now - lastGood < BLIND_MS) engine?.tile() else null
        CarMessage.free(this, tile, fast)
        log?.run {
            note("screen", "${CarScreen.connected(this@DriveService)}")
            note("tile", tile?.text)
            note("listener", if (!Navigation.allowed(this@DriveService)) "off" else if (Navigation.connected) "on" else "missing")
            note("maps", if (Navigation.title == null) "no route" else "route")
            tick()
        }
        if (CarScreen.connected(this)) {
            lastScreen = now
            lastMoved = now // a closed road can take hours; the end of the drive is the disconnect
        } else if (lastScreen != 0L && now - lastScreen > SCREEN_GONE_MS) {
            Log.i(TAG, "stopped, Android Auto is disconnected")
            ending = "car screen gone"
            return closeApp()
        }
        if (now - lastMoved > IDLE_MS) {
            Log.i(TAG, "stopped, no driving for a long time")
            ending = "no driving"
            return closeApp()
        }
        handler.postDelayed(::tick, if (interval > 1000) SLOW_TICK_MS else 1000)
    }

    private fun onScreen() = Display.get(this) == Display.TILE && CarScreen.connected(this)

    private fun followRoute(e: Engine) {
        val now = SystemClock.elapsedRealtime()
        val title = Navigation.title
        // While Maps calculates a new route there is no distance for a moment.
        val metres = title?.let { t -> e.chain?.let { Route.leavesIn(t, it.ref) } }
        if (metres == null && now - exitSeen < ROUTE_GONE_MS) return
        if (metres != null) exitSeen = now
        if (title == route && e.chain === routeChain) return
        route = title
        routeChain = e.chain
        e.setExit(metres)
        // Only on the Autobahn and only with the diagnosis on: shows texts of Google Maps this app does not understand.
        if (e.chain != null) log?.note("route", "$metres $title")
    }

    /** Ends the drive and removes the app from the screen and the list of recent apps. */
    private fun closeApp() {
        getSystemService(ActivityManager::class.java).appTasks.forEach { it.finishAndRemoveTask() }
        stopSelf()
    }

    override fun onLocationChanged(l: Location) {
        val e = engine ?: return
        fast = l.speed > if (fast) FAST - 1.5f else FAST
        val fix = Fix(
            System.currentTimeMillis(), l.latitude, l.longitude, l.speed.toDouble(),
            // Some receivers report exactly 0 instead of "unknown"; the course then comes from the positions.
            if (l.hasBearing() && l.bearing != 0f) l.bearing.toDouble() else null, if (l.hasAccuracy()) l.accuracy.toDouble() else 20.0,
        )
        log?.fix(fix)
        e.update(fix) { followRoute(e) }
        if (fix.accuracy > Matcher.MAX_ACCURACY) return
        lastGood = SystemClock.elapsedRealtime()
        found()
        if (fix.speed > 5) lastMoved = lastGood
        val c = e.chain
        onAutobahn = c != null
        locate(pace(fix, onAutobahn))
        if (c != null) data?.let { d ->
            sites.refresh(d, c.ref, { handler.post(it) }) { found ->
                Log.i(TAG, "${c.ref}: ${found.size} active construction sites")
                log?.note("sites", "${c.ref} ${found.size}")
                engine?.setOverlays(found)
            }
        }
        val s = e.section()
        if (c != null) log?.run { note("limit", "${c.ref} ${c.direction} ${s?.kind} ${s?.limit}") } else log?.note("limit", null)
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
        Widget.draw(this, text)
        getSystemService(NotificationManager::class.java).notify(NOTE, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val mute = PendingIntent.getService(this, 3, Intent(this, DriveService::class.java).setAction(MUTE), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DriveService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, if (onAutobahn) CHANNEL else QUIET)
            .setSmallIcon(R.drawable.ic_drive)
            .setContentTitle(text)
            .setContentText(getString(if (Voices.silent(this)) R.string.is_muted else R.string.is_on))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .addAction(Notification.Action.Builder(null, getString(if (Voices.silent(this)) R.string.unmute else R.string.mute), mute).build())
            .addAction(Notification.Action.Builder(null, getString(R.string.quit), stop).build())
            .apply { if (Build.VERSION.SDK_INT >= 31) setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE) }
            .build()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        handler.post {
            // On this thread, so that a position being handled right now cannot ask for more afterwards.
            getSystemService(LocationManager::class.java).run {
                removeUpdates(this@DriveService)
                unregisterGnssStatusCallback(satellites)
            }
            log?.close(ending)
            log = null
            if (wake.isHeld) wake.release()
            // A status or announcement may have been posted while the service was stopping.
            CarMessage.clear(this)
            getSystemService(NotificationManager::class.java).cancel(NOTE)
        }
        thread.quitSafely()
        sites.close()
        speaker.close()
        running = false
        onAutobahn = false
        status = null
        Widget.draw(this, null)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "running"
        private const val QUIET = "waiting"
        private const val NOTE = 1
        private const val IDLE_MS = 60 * 60_000L
        private const val FAST = 135 / 3.6f // just for fun: above this the "free" sign turns into a rainbow
        private const val ROUTE_GONE_MS = 30_000L
        private const val LISTEN_MS = 30_000L
        private const val STANDING_MS = 2 * 60_000L
        private const val SLOW_TICK_MS = 5_000L
        private const val BLIND_MS = 120_000L
        private const val SCREEN_GONE_MS = 20_000L // a loose cable must not end the drive
        const val STOP = "stop"
        const val MUTE = "mute"
        const val READ = "read"
        @Volatile var running = false; private set
        @Volatile var onAutobahn = false; private set
        @Volatile var status: String? = null; private set

        fun start(c: Context) = c.startForegroundService(Intent(c, DriveService::class.java))
        fun mute(c: Context) = c.startService(Intent(c, DriveService::class.java).setAction(MUTE))
        fun close(c: Context) = c.startService(Intent(c, DriveService::class.java).setAction(STOP))
        fun stop(c: Context) = c.stopService(Intent(c, DriveService::class.java))
    }
}
