package com.ilan.carlauncher

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

// ======================= איפה חניתי =======================

data class ParkSpot(val lat: Double, val lon: Double, val time: Long, val address: String)

object Parking {
    const val NOTE_ID = 41
    private const val CH = "parking"

    var spot by mutableStateOf<ParkSpot?>(null)

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("parking", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        val p = sp(ctx)
        val lat = p.getFloat("lat", 0f).toDouble()
        spot = if (lat == 0.0) null else ParkSpot(lat, p.getFloat("lon", 0f).toDouble(), p.getLong("time", 0L), p.getString("addr", "") ?: "")
    }

    private fun persist(ctx: Context, s: ParkSpot?) {
        spot = s
        sp(ctx).edit().apply {
            if (s == null) clear()
            else putFloat("lat", s.lat.toFloat()).putFloat("lon", s.lon.toFloat()).putLong("time", s.time).putString("addr", s.address)
        }.apply()
    }

    fun clear(ctx: Context) {
        persist(ctx, null)
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(NOTE_ID) }
    }

    /**
     * Called when the car's Bluetooth disconnects. Uses the last point of the trip being recorded
     * (the trip service has fresh GPS); otherwise the phone's last known location.
     */
    @SuppressLint("MissingPermission")
    fun saveOnDisconnect(ctx: Context) {
        CarStore.load(ctx)
        val now = System.currentTimeMillis()
        val a = CarStore.active
        var lat = 0.0; var lon = 0.0
        if (a != null && a.lastLat != 0.0 && now - a.lastUpdate < 15 * 60_000L) { lat = a.lastLat; lon = a.lastLon }
        if (lat == 0.0 && ctx.hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) {
            val lm = ctx.getSystemService(LocationManager::class.java)
            val best = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
                .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
                .filter { now - it.time < 15 * 60_000L }
                .maxByOrNull { it.time }
            if (best != null) { lat = best.latitude; lon = best.longitude }
        }
        if (lat == 0.0) return
        save(ctx, lat, lon)
    }

    /** Save a spot (also used by "save here"), find its address, and post a notification with walking navigation. */
    fun save(ctx: Context, lat: Double, lon: Double) {
        val app = ctx.applicationContext
        persist(app, ParkSpot(lat, lon, System.currentTimeMillis(), ""))
        notifyParked(app)
        placeName(app, lat, lon) { addr ->
            val cur = spot ?: return@placeName
            if (cur.lat == lat && cur.lon == lon && addr.isNotBlank()) { persist(app, cur.copy(address = addr)); notifyParked(app) }
        }
    }

    private fun notifyParked(ctx: Context) {
        val s = spot ?: return
        if (Build.VERSION.SDK_INT >= 33 && !ctx.hasPerm(Manifest.permission.POST_NOTIFICATIONS)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "איפה חניתי", NotificationManager.IMPORTANCE_LOW))
        val walk = PendingIntent.getActivity(ctx, 41, walkIntent(s), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("🅿️ מיקום החניה נשמר")
            .setContentText(s.address.ifBlank { "הקש כדי לנווט ברגל לרכב" })
            .setContentIntent(walk)
            .addAction(0, "🚶 נווט ברגל לרכב", walk)
            .setOnlyAlertOnce(true)
            .build()
        runCatching { nm.notify(NOTE_ID, n) }
    }

    /** Walking directions in Google Maps (Waze has no walking mode). */
    fun walkIntent(s: ParkSpot): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${s.lat},${s.lon}&travelmode=walking"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun walkTo(ctx: Context) {
        val s = spot ?: return
        val maps = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${s.lat},${s.lon}&mode=w"))
            .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { ctx.startActivity(maps) }.onFailure { runCatching { ctx.startActivity(walkIntent(s)) } }
    }

    fun showOnMap(ctx: Context) {
        val s = spot ?: return
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${s.lat},${s.lon}?q=${s.lat},${s.lon}(${Uri.encode("הרכב שלי")})"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

// ======================= התרעת מזג אוויר =======================

/**
 * At the start of a drive: checks the forecast for the next 3 hours where you are (Open-Meteo, no key needed)
 * and warns about heavy rain, thunderstorms or a heatwave (שרב).
 */
object Weather {
    var alert by mutableStateOf<String?>(null)

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("weather", Context.MODE_PRIVATE)

    fun enabled(ctx: Context) = sp(ctx).getBoolean("enabled", true)
    fun setEnabled(ctx: Context, v: Boolean) { sp(ctx).edit().putBoolean("enabled", v).apply(); if (!v) alert = null }

    /** Once per drive (per Bluetooth connection); when opened by hand, at most every 3 hours. */
    fun maybeCheck(ctx: Context) {
        if (!enabled(ctx) || !ctx.hasPerm(Manifest.permission.ACCESS_FINE_LOCATION)) return
        val p = sp(ctx)
        val conn = Prefs(ctx).connectedAt
        val now = System.currentTimeMillis()
        val due = if (conn > 0) p.getLong("checkedConn", 0L) != conn else now - p.getLong("checkedAt", 0L) > 3 * 3600_000L
        if (!due) return
        p.edit().putLong("checkedConn", conn).putLong("checkedAt", now).apply()
        currentLocation(ctx) { loc -> if (loc != null) fetch(ctx.applicationContext, loc.latitude, loc.longitude) }
    }

    private fun fetch(ctx: Context, lat: Double, lon: Double) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val msg = runCatching {
                val url = URL("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon" +
                    "&hourly=precipitation,temperature_2m,weather_code&forecast_hours=3&timezone=auto")
                val c = url.openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                val body = c.inputStream.bufferedReader().use { it.readText() }
                analyse(JSONObject(body))
            }.getOrNull()
            main.post {
                alert = msg
                if (msg != null) Speaker.sayAuto(ctx, "שים לב: $msg", evenWithMusic = true)
            }
        }.start()
    }

    private fun analyse(j: JSONObject): String? {
        val h = j.getJSONObject("hourly")
        val times = h.getJSONArray("time")
        val rain = h.getJSONArray("precipitation")
        val temp = h.getJSONArray("temperature_2m")
        val code = h.getJSONArray("weather_code")
        val parts = mutableListOf<String>()
        var storm: String? = null
        var heavy: String? = null
        var maxRain = 0.0
        var maxTemp = -100.0
        for (i in 0 until times.length()) {
            val hour = times.getString(i).substringAfter('T').take(5)
            val r = rain.optDouble(i, 0.0)
            val t = temp.optDouble(i, 0.0)
            val wc = code.optInt(i, 0)
            if (wc in 95..99 && storm == null) storm = hour
            if ((r >= 4.0 || wc == 65 || wc == 82) && heavy == null) heavy = hour
            maxRain = maxOf(maxRain, r); maxTemp = maxOf(maxTemp, t)
        }
        if (storm != null) parts += "סופת רעמים צפויה סביב $storm"
        if (heavy != null) parts += "גשם כבד צפוי סביב $heavy (עד ${"%.0f".format(maxRain)} מ״מ בשעה)"
        if (maxTemp >= 35) parts += "שרב – עד ${"%.0f".format(maxTemp)}°"
        return if (parts.isEmpty()) null else parts.joinToString(" · ")
    }
}

// ======================= תזכורת קילומטראז' שבועית =======================

/**
 * Weekly "type the odometer from the dashboard" — shown only right after a real drive ends
 * (the car's Bluetooth disconnects when the engine is switched off, so you are still in the seat).
 * Until you actually update it, it comes back at the end of the next drive (at most once a day).
 */
object OdoReminder {
    private const val ID = 43
    private const val WEEK = 7 * 24 * 3600_000L
    private const val DAY = 20 * 3600_000L

    fun maybe(ctx: Context, drivingSince: Long) {
        val app = ctx.applicationContext
        val now = System.currentTimeMillis()
        // a real drive just ended (connected to the car for at least 3 minutes), not a Bluetooth blip
        if (drivingSince <= 0 || now - drivingSince < 3 * 60_000L) return
        val sp = app.getSharedPreferences("odo_reminder", Context.MODE_PRIVATE)
        CarStore.load(app)
        if (now - CarStore.info.odoBaseAt < WEEK) return            // updated during the last week
        if (now - sp.getLong("last", 0L) < DAY) return               // already reminded today
        if (Build.VERSION.SDK_INT >= 33 && !app.hasPerm(Manifest.permission.POST_NOTIFICATIONS)) return
        sp.edit().putLong("last", now).apply()
        val nm = app.getSystemService(NotificationManager::class.java)
        // high importance: pops up on the screen with a sound, so it is seen before leaving the car
        nm.createNotificationChannel(NotificationChannel("odo_now", "תזכורת קילומטראז׳", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(app, 43, Launch.mainIntent(app).putExtra("screen", "car").putExtra("tab", "car").putExtra("odo", true),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(app, "odo_now")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("⏱ לפני שיוצאים מהרכב: עדכון קילומטראז׳")
            .setContentText("הקלד את הקילומטראז׳ מלוח השעונים, כדי שהיומן יישאר מדויק")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(open).addAction(0, "עדכן עכשיו", open).setAutoCancel(true)
            .build()
        runCatching { nm.notify(ID, n) }
    }
}
