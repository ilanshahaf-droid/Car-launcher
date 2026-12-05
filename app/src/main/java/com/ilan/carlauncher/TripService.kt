package com.ilan.carlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Records a trip while the car is connected: distance from GPS, start/end place.
 * Started when the car's Bluetooth connects (or from the trips screen), ended on disconnect.
 */
class TripService : Service(), LocationListener {

    companion object {
        private const val CH = "trip"
        private const val CH_DUE = "car_due"
        private const val ID = 31
        private const val ID_DUE = 32
        private const val ACTION_STOP = "com.ilan.carlauncher.TRIP_STOP"
        /** A trip that was cut off less than this ago is continued instead of starting a new one */
        private const val RESUME_GAP = 10 * 60_000L

        @Volatile var running = false

        fun canRun(ctx: Context) = ctx.hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)

        fun start(ctx: Context) {
            if (!canRun(ctx)) return
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, TripService::class.java)) }
        }

        /** Ends the trip (saves it) and stops recording. */
        fun stop(ctx: Context) {
            if (running) runCatching { ctx.startService(Intent(ctx, TripService::class.java).setAction(ACTION_STOP)) }
            else finishStale(ctx, force = true)
        }

        /** A trip left "active" (service killed, phone restarted): close it with what we have. */
        fun finishStale(ctx: Context, force: Boolean = false) {
            CarStore.load(ctx)
            val a = CarStore.active ?: return
            if (running) return
            if (!force && System.currentTimeMillis() - a.lastUpdate < RESUME_GAP) return
            finish(ctx, a, a.lastUpdate)
        }

        private fun finish(ctx: Context, a: ActiveTrip, end: Long) {
            CarStore.active = null
            CarStore.save(ctx)
            // ignore Bluetooth blips / parking-lot moves
            if (a.km < 0.3 && end - a.start < 3 * 60_000L) return
            val id = a.start
            val fromPlace = CarStore.placeAt(a.lat, a.lon)
            val toPlace = CarStore.placeAt(a.lastLat, a.lastLon)
            val t = Trip(id, a.start, end, a.km, fromPlace?.name ?: "", toPlace?.name ?: "",
                a.lat, a.lon, a.lastLat, a.lastLon,
                work = fromPlace?.work == true || toPlace?.work == true, car = a.car)
            CarStore.upsertTrip(ctx, t)
            val app = ctx.applicationContext
            if (fromPlace == null) placeName(app, a.lat, a.lon) { s ->
                CarStore.trips.firstOrNull { it.id == id }?.let { CarStore.upsertTrip(app, it.copy(from = it.from.ifBlank { s })) }
            }
            if (toPlace == null) placeName(app, a.lastLat, a.lastLon) { s ->
                CarStore.trips.firstOrNull { it.id == id }?.let { CarStore.upsertTrip(app, it.copy(to = it.to.ifBlank { s })) }
            }
        }

        /** Once a day, at the start of a drive: a notification if the test / insurance / service is due soon. */
        fun dueAlert(ctx: Context) {
            val today = startOfDay(System.currentTimeMillis())
            if (CarStore.lastAlertDay == today) return
            val odo = CarStore.odometer()
            val due = CarStore.items.filter { itemStatus(it, odo) >= 1 }
            if (due.isEmpty()) return
            CarStore.lastAlertDay = today; CarStore.save(ctx)
            val text = due.joinToString(" · ") { "${it.title}: ${itemDueText(it, odo)}" }
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CH_DUE, "תזכורות לרכב", NotificationManager.IMPORTANCE_DEFAULT))
            val pi = PendingIntent.getActivity(ctx, 5, Launch.mainIntent(ctx).putExtra("screen", "car"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(ctx, CH_DUE)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("🚗 תזכורת לרכב")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pi).setAutoCancel(true)
                .build()
            if (Build.VERSION.SDK_INT < 33 || ctx.hasPerm(Manifest.permission.POST_NOTIFICATIONS)) runCatching { nm.notify(ID_DUE, n) }
        }
    }

    private var lastSave = 0L
    private var lastNotify = 0L
    private var gotFix = false

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        CarStore.load(this)
        if (intent?.action == ACTION_STOP) {
            CarStore.active?.let { finish(this, it, System.currentTimeMillis()) }
            stopSelf(); return START_NOT_STICKY
        }
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, note(CarStore.active?.km ?: 0.0), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(ID, note(CarStore.active?.km ?: 0.0))
        }.isSuccess
        if (!ok || !canRun(this)) { stopSelf(); return START_NOT_STICKY }
        if (running) return START_NOT_STICKY
        running = true

        val now = System.currentTimeMillis()
        val a = CarStore.active
        if (a != null && now - a.lastUpdate >= RESUME_GAP) finish(this, a, a.lastUpdate)
        if (CarStore.active == null) {
            CarStore.active = ActiveTrip(now, 0.0, 0.0, 0.0, 0.0, 0.0, now, Prefs(this).carName)
            CarStore.save(this, sync = false)
        }
        gotFix = CarStore.active?.lat != 0.0
        dueAlert(this)

        val lm = getSystemService(LocationManager::class.java)
        runCatching { lm.removeUpdates(this) }
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { p ->
            runCatching { if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 3000L, 10f, this, Looper.getMainLooper()) }
        }
        return START_NOT_STICKY
    }

    private fun note(km: Double) = run {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "הקלטת נסיעה", NotificationManager.IMPORTANCE_MIN))
        NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("מצב נהיגה · מקליט נסיעה · ${fmtKm(km)} ק״מ")
            .setContentIntent(PendingIntent.getActivity(this, 4, Launch.mainIntent(this).putExtra("screen", "car"),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setOngoing(true).setOnlyAlertOnce(true)
            .build()
    }

    // ---- protection against wrong GPS (spoofing / jamming, common in the north) ----
    private var lastNet: Location? = null      // last cell/Wi-Fi fix: rough but never spoofed
    private var spoofedAt = 0L                 // last time GPS disagreed with the network location
    private var rejects = 0                    // consecutive "impossible jump" fixes

    private fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Float {
        val d = FloatArray(1); Location.distanceBetween(aLat, aLon, bLat, bLon, d); return d[0]
    }

    override fun onLocationChanged(loc: Location) {
        val a = CarStore.active ?: return
        val now = System.currentTimeMillis()

        if (loc.provider == LocationManager.NETWORK_PROVIDER) {
            lastNet = loc
            // while GPS is untrustworthy, measure with network fixes (coarser, big steps only)
            if (now - spoofedAt < 60_000L) netStep(a, loc, now)
            return
        }
        if (loc.accuracy > 50) return

        // GPS far away from where the cell network says we are → fake position, ignore it
        val net = lastNet
        if (net != null && now - net.time < 10 * 60_000L &&
            dist(loc.latitude, loc.longitude, net.latitude, net.longitude) > 20_000f + net.accuracy) {
            spoofedAt = now
            // if the trip was anchored on a fake point, move the anchor to the real (network) position
            if (gotFix && dist(a.lastLat, a.lastLon, net.latitude, net.longitude) > 20_000f + net.accuracy) {
                CarStore.active = if (a.km < 0.5) a.copy(lat = net.latitude, lon = net.longitude, lastLat = net.latitude, lastLon = net.longitude, lastUpdate = now)
                    else a.copy(lastLat = net.latitude, lastLon = net.longitude, lastUpdate = now)
            }
            return
        }

        if (!gotFix) {
            gotFix = true
            CarStore.active = a.copy(lat = loc.latitude, lon = loc.longitude, lastLat = loc.latitude, lastLon = loc.longitude, lastUpdate = now)
            CarStore.save(this, sync = false); lastSave = now
            return
        }
        val d = dist(a.lastLat, a.lastLon, loc.latitude, loc.longitude)
        // jitter filter: only move on after a real step; drop impossible jumps (> 250 km/h)
        val dt = (now - a.lastUpdate).coerceAtLeast(1000L) / 1000.0
        if (d < maxOf(20f, loc.accuracy)) { rejects = 0; CarStore.active = a.copy(lastUpdate = now); maybeSave(now); return }
        if (d / dt > 70) {
            // many impossible jumps in a row = the previous anchor was the wrong one → re-anchor (no distance added)
            if (++rejects >= 5) {
                rejects = 0
                CarStore.active = if (a.km < 0.5) a.copy(lat = loc.latitude, lon = loc.longitude, lastLat = loc.latitude, lastLon = loc.longitude, lastUpdate = now)
                    else a.copy(lastLat = loc.latitude, lastLon = loc.longitude, lastUpdate = now)
            }
            return
        }
        rejects = 0
        CarStore.active = a.copy(km = a.km + d / 1000.0, lastLat = loc.latitude, lastLon = loc.longitude, lastUpdate = now)
        maybeSave(now)
    }

    /** Distance from network fixes while GPS is fake: only clear moves larger than the fix's own error. */
    private fun netStep(a: ActiveTrip, loc: Location, now: Long) {
        if (loc.accuracy > 400) return
        if (!gotFix || a.lastLat == 0.0) {
            gotFix = true
            CarStore.active = a.copy(lat = loc.latitude, lon = loc.longitude, lastLat = loc.latitude, lastLon = loc.longitude, lastUpdate = now)
            return
        }
        val d = dist(a.lastLat, a.lastLon, loc.latitude, loc.longitude)
        val dt = (now - a.lastUpdate).coerceAtLeast(1000L) / 1000.0
        if (d < maxOf(300f, loc.accuracy) || d / dt > 70) return
        CarStore.active = a.copy(km = a.km + d / 1000.0, lastLat = loc.latitude, lastLon = loc.longitude, lastUpdate = now)
        maybeSave(now)
    }

    private fun maybeSave(now: Long) {
        if (now - lastSave > 60_000L) { CarStore.save(this, sync = false); lastSave = now }
        if (now - lastNotify > 30_000L) {
            lastNotify = now
            runCatching { getSystemService(NotificationManager::class.java).notify(ID, note(CarStore.active?.km ?: 0.0)) }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    override fun onDestroy() {
        running = false
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(this) }
        CarStore.save(this, touch = false)
        super.onDestroy()
    }
}
