package com.ilan.carlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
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
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

/** A gate without PalGate auto-open: when we get within [radius] metres, PalGate is brought up. */
/** [auto] = bring PalGate up when approaching this gate (can be switched off per gate in settings). */
data class Gate(val name: String, val lat: Double, val lon: Double, val radius: Int = 150, val auto: Boolean = true)

object GateStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("gates", Context.MODE_PRIVATE)

    fun load(ctx: Context): List<Gate> = runCatching {
        val arr = JSONArray(sp(ctx).getString("list", "[]"))
        (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            Gate(o.getString("name"), o.getDouble("lat"), o.getDouble("lon"), o.optInt("radius", 150), o.optBoolean("auto", true))
        }
    }.getOrDefault(emptyList())

    fun save(ctx: Context, list: List<Gate>) {
        val arr = JSONArray()
        list.forEach { arr.put(JSONObject().put("name", it.name).put("lat", it.lat).put("lon", it.lon).put("radius", it.radius).put("auto", it.auto)) }
        sp(ctx).edit().putString("list", arr.toString()).apply()
    }

    fun enabled(ctx: Context) = sp(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("enabled", v).apply()
}

/** Foreground service that watches the location while driving mode is on. */
class GateWatchService : Service(), LocationListener {

    companion object {
        private const val CH = "gates"
        private const val CH_ALERT = "gate_alert"
        private const val ID = 21
        private const val ID_ALERT = 22
        private const val COOLDOWN = 5 * 60_000L

        fun canRun(ctx: Context) = GateStore.enabled(ctx) && GateStore.load(ctx).any { it.auto } &&
            ctx.hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)

        fun start(ctx: Context) {
            if (!canRun(ctx)) { stop(ctx); return }
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, GateWatchService::class.java)) }
        }

        fun stop(ctx: Context) { runCatching { ctx.stopService(Intent(ctx, GateWatchService::class.java)) } }
    }

    private var gates: List<Gate> = emptyList()
    private val lastFired = mutableMapOf<String, Long>()
    private val inside = mutableSetOf<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "מעקב שערים", NotificationManager.IMPORTANCE_MIN))
        val open = PendingIntent.getActivity(this, 1, Launch.mainIntent(this), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("מצב נהיגה · מעקב שערים פעיל")
            .setContentIntent(open).setOngoing(true)
            .addAction(0, "כיבוי מצב נהיגה", PendingIntent.getBroadcast(this, 3,
                Intent(this, ExitReceiver::class.java), PendingIntent.FLAG_IMMUTABLE))
            .build()
        val ok = runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(ID, n)
        }.isSuccess
        if (!ok) { stopSelf(); return START_NOT_STICKY }   // e.g. not allowed from background

        gates = GateStore.load(this).filter { it.auto }
        if (gates.isEmpty() || !hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) { stopSelf(); return START_NOT_STICKY }
        val lm = getSystemService(LocationManager::class.java)
        runCatching { lm.removeUpdates(this) }
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).forEach { p ->
            runCatching { if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 4000L, 10f, this, Looper.getMainLooper()) }
        }
        return START_NOT_STICKY
    }

    override fun onLocationChanged(loc: Location) {
        if (loc.accuracy > 120) return
        val now = System.currentTimeMillis()
        gates.forEach { g ->
            val d = FloatArray(1)
            Location.distanceBetween(loc.latitude, loc.longitude, g.lat, g.lon, d)
            val key = g.name + g.lat + g.lon
            if (d[0] <= g.radius) {
                if (key !in inside && now - (lastFired[key] ?: 0L) > COOLDOWN) {
                    inside += key; lastFired[key] = now
                    fire(g)
                }
            } else if (d[0] > g.radius * 2) inside -= key   // hysteresis: must really leave before it can fire again
        }
    }

    private fun fire(g: Gate) {
        Speaker.sayAuto(this, "מתקרב לשער ${g.name}")
        val intent = packageManager.getLaunchIntentForPackage("com.bluegate.app")?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (intent != null && Settings.canDrawOverlays(this) && runCatching { startActivity(intent) }.isSuccess) return
        // Fallback: heads-up notification that opens PalGate
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_ALERT, "התקרבות לשער", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(this, 2, intent ?: Launch.mainIntent(this),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(this, CH_ALERT)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("מתקרב לשער ${g.name}")
            .setContentText("הקש לפתיחת פלגייט")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(Notification.CATEGORY_NAVIGATION)
            .setContentIntent(pi).setFullScreenIntent(pi, true).setAutoCancel(true)
            .build()
        runCatching { nm.notify(ID_ALERT, n) }
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    override fun onProviderEnabled(provider: String) {}
    override fun onProviderDisabled(provider: String) {}

    override fun onDestroy() {
        runCatching { getSystemService(LocationManager::class.java).removeUpdates(this) }
        super.onDestroy()
    }
}

/** One-shot current location (for "add gate here"). */
@SuppressLint("MissingPermission")
fun currentLocation(ctx: Context, cb: (Location?) -> Unit) {
    if (!ctx.hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) { cb(null); return }
    val lm = ctx.getSystemService(LocationManager::class.java)
    val provider = if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else LocationManager.NETWORK_PROVIDER
    if (Build.VERSION.SDK_INT >= 30) {
        runCatching { lm.getCurrentLocation(provider, null, ctx.mainExecutor) { cb(it ?: lm.getLastKnownLocation(provider)) } }
            .onFailure { cb(null) }
    } else {
        @Suppress("DEPRECATION")
        runCatching { lm.requestSingleUpdate(provider, { cb(it) }, Looper.getMainLooper()) }.onFailure { cb(null) }
    }
}

/** Address → coordinates, off the main thread. */
fun geocode(ctx: Context, address: String, cb: (Double?, Double?) -> Unit) {
    val main = android.os.Handler(Looper.getMainLooper())
    Thread {
        val r = runCatching {
            @Suppress("DEPRECATION")
            android.location.Geocoder(ctx, java.util.Locale("he", "IL")).getFromLocationName(address, 1)?.firstOrNull()
        }.getOrNull()
        main.post { cb(r?.latitude, r?.longitude) }
    }.start()
}
