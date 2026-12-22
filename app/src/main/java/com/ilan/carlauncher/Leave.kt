package com.ilan.carlauncher

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import androidx.activity.compose.setContent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

// ======================= "מתי לצאת" – leave-time planner =======================

/**
 * A planned drive: get to [destName] by [arriveAt]. [travelMin] is the estimated drive (with the traffic allowance),
 * [bufferMin] a safety margin; departure = arrival − travel − buffer. A reminder fires [remindBefore] minutes before it.
 */
data class LeavePlan(
    val id: Long, val destName: String, val lat: Double, val lon: Double, val arriveAt: Long,
    val fromLat: Double, val fromLon: Double, val fromName: String,
    val travelMin: Int, val bufferMin: Int, val remind: Boolean, val remindBefore: Int, val calcAt: Long,
    /** "google" = Google predicted traffic, "est" = open route service + rush-hour allowance */
    val source: String = "est",
    /** made from a fixed weekly trip ([LeaveTemplate.id]); 0 = planned by hand */
    val tpl: Long = 0L,
    /** made from a calendar event: "eventId@begin#location" ("" = not from the calendar) */
    val cal: String = "",
) {
    val departAt get() = arriveAt - (travelMin + bufferMin) * 60_000L
}

/** What the planner dialog starts with (e.g. from a calendar event). */
/** [editOf]: the planner opens on an existing trip; saving replaces it. */
data class LeaveDraft(val destText: String = "", val arriveAt: Long = 0L, val editOf: LeavePlan? = null,
    /** true = the dialog edits a fixed weekly trip ([tplEdit] or a new one) instead of one trip */
    val template: Boolean = false, val tplEdit: LeaveTemplate? = null)

/** A fixed (default) trip on chosen weekdays, e.g. Monday from home to ק.ש.ר, arriving 16:00. [days] are Calendar.DAY_OF_WEEK values. */
data class LeaveTemplate(
    val id: Long, val days: Set<Int>, val destName: String, val lat: Double, val lon: Double,
    val fromName: String, val fromLat: Double, val fromLon: Double, val hour: Int, val minute: Int,
    val bufferMin: Int, val remind: Boolean, val remindBefore: Int,
    /** every [every] weeks, counting from the week of [anchor] (0 = from now); not after [until] (0 = no end) */
    val every: Int = 1, val anchor: Long = 0L, val until: Long = 0L,
) {
    /** does this fixed trip happen on [day] (any time on that day)? */
    fun on(day: Long): Boolean {
        val c = Calendar.getInstance().apply { timeInMillis = day }
        if (c.get(Calendar.DAY_OF_WEEK) !in days) return false
        val d = startOfDay(day)
        if (anchor > 0 && d < startOfDay(anchor)) return false
        if (until > 0 && d > startOfDay(until)) return false
        if (every <= 1 || anchor == 0L) return true
        val weeks = Math.floorDiv(weekStart(d) - weekStart(startOfDay(anchor)) + 3 * 3600_000L, 7 * 86_400_000L)
        return weeks % every == 0L
    }
}

/** Sunday 00:00 of the week of [t] */
fun weekStart(t: Long): Long = Calendar.getInstance().apply {
    timeInMillis = startOfDay(t); add(Calendar.DAY_OF_YEAR, -(get(Calendar.DAY_OF_WEEK) - Calendar.SUNDAY))
}.timeInMillis

object Leave {
    var plans by mutableStateOf<List<LeavePlan>>(emptyList())

    private fun sp(ctx: Context) = ctx.applicationContext.getSharedPreferences("leave", Context.MODE_PRIVATE)

    fun load(ctx: Context) {
        val now = System.currentTimeMillis()
        plans = runCatching {
            val a = JSONArray(sp(ctx).getString("plans", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                LeavePlan(o.getLong("id"), o.getString("dest"), o.getDouble("lat"), o.getDouble("lon"), o.getLong("arrive"),
                    o.optDouble("flat", 0.0), o.optDouble("flon", 0.0), o.optString("from"),
                    o.optInt("travel"), o.optInt("buffer", 10), o.optBoolean("remind", true), o.optInt("before", 5), o.optLong("calc"), o.optString("src", "est"), o.optLong("tpl"), o.optString("cal"))
            }
        }.getOrDefault(emptyList()).filter { it.arriveAt > now - 30 * 60_000L }.sortedBy { it.arriveAt }
        templates = runCatching {
            val a = JSONArray(sp(ctx).getString("templates", "[]"))
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i); val d = o.getJSONArray("days")
                LeaveTemplate(o.getLong("id"), (0 until d.length()).map { d.getInt(it) }.toSet(), o.getString("dest"), o.getDouble("lat"), o.getDouble("lon"),
                    o.getString("from"), o.getDouble("flat"), o.getDouble("flon"), o.getInt("h"), o.getInt("m"),
                    o.optInt("buffer", 10), o.optBoolean("remind", true), o.optInt("before", 5),
                    o.optInt("every", 1), o.optLong("anchor"), o.optLong("until"))
            }
        }.getOrDefault(emptyList())
        val today = startOfDay(now)
        handled = (sp(ctx).getStringSet("handled", emptySet()) ?: emptySet()).filter { (it.substringAfter('@').toLongOrNull() ?: 0) >= today }.toMutableSet()
    }

    // ---------------- fixed weekly trips ----------------
    var templates by mutableStateOf<List<LeaveTemplate>>(emptyList())
    /** "templateId@day" of days whose fixed trip was changed or deleted – not created again */
    private var handled = mutableSetOf<String>()
    private fun hkey(tpl: Long, at: Long) = "$tpl@${startOfDay(at)}"

    private fun persistTemplates(ctx: Context) {
        val a = JSONArray()
        templates.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("days", JSONArray(t.days.toList())).put("dest", t.destName).put("lat", t.lat).put("lon", t.lon)
                .put("from", t.fromName).put("flat", t.fromLat).put("flon", t.fromLon).put("h", t.hour).put("m", t.minute)
                .put("buffer", t.bufferMin).put("remind", t.remind).put("before", t.remindBefore).put("every", t.every).put("anchor", t.anchor).put("until", t.until))
        }
        sp(ctx).edit().putString("templates", a.toString()).putStringSet("handled", handled.toSet()).apply()
    }

    /** Saves a fixed trip; its upcoming trips are made again from it (days already changed by hand stay as they are). */
    fun putTemplate(ctx: Context, t: LeaveTemplate) {
        templates = templates.filterNot { it.id == t.id } + t
        persistTemplates(ctx)
        val now = System.currentTimeMillis()
        plans.filter { it.tpl == t.id && it.arriveAt > now }.forEach { removeQuiet(ctx, it.id) }
        fillWeek(ctx)
    }

    fun removeTemplate(ctx: Context, id: Long) {
        templates = templates.filterNot { it.id == id }
        persistTemplates(ctx)
        val now = System.currentTimeMillis()
        plans.filter { it.tpl == id && it.arriveAt > now }.forEach { removeQuiet(ctx, it.id) }
    }

    @Volatile private var filling = false

    /** a calendar event with an address */
    private data class CalEv(val key: String, val title: String, val loc: String, val begin: Long, val end: Long)

    private fun calEvents(ctx: Context, from: Long, to: Long): List<CalEv>? {
        val pr = Prefs(ctx)
        if (!pr.leaveCal || !ctx.hasPerm(android.Manifest.permission.READ_CALENDAR)) return null
        val ids = pr.leaveCalIds
        val uri = android.provider.CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            android.content.ContentUris.appendId(it, from); android.content.ContentUris.appendId(it, to)
        }.build()
        val out = mutableListOf<CalEv>()
        runCatching {
            ctx.contentResolver.query(uri, arrayOf(
                android.provider.CalendarContract.Instances.EVENT_ID, android.provider.CalendarContract.Instances.TITLE,
                android.provider.CalendarContract.Instances.EVENT_LOCATION, android.provider.CalendarContract.Instances.BEGIN,
                android.provider.CalendarContract.Instances.END, android.provider.CalendarContract.Instances.ALL_DAY,
                android.provider.CalendarContract.Instances.CALENDAR_ID, android.provider.CalendarContract.Instances.SELF_ATTENDEE_STATUS),
                null, null, android.provider.CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
                while (c.moveToNext()) {
                    val loc = c.getString(2)?.trim().orEmpty()
                    if (loc.isEmpty() || c.getInt(5) == 1) continue
                    if (c.getInt(7) == android.provider.CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    if (ids.isNotEmpty() && c.getLong(6).toString() !in ids) continue
                    // online meetings are not trips
                    if (Regex("zoom|teams|meet\\.google|http|וידאו|זום|טימס", RegexOption.IGNORE_CASE).containsMatchIn(loc)) continue
                    val b = c.getLong(3)
                    out += CalEv("cal:${c.getLong(0)}@$b#${loc.hashCode()}", c.getString(1)?.ifBlank { null } ?: loc, loc, b, c.getLong(4))
                }
            }
        }
        return out
    }

    private val geoCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Double, Double>>()
    private fun geocodeBlocking(ctx: Context, a: String): Pair<Double, Double>? = geoCache[a] ?: runCatching {
        @Suppress("DEPRECATION")
        android.location.Geocoder(ctx, Locale("he", "IL")).getFromLocationName(a, 1)?.firstOrNull()?.let { it.latitude to it.longitude }
    }.getOrNull()?.also { geoCache[a] = it }

    private fun near(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Boolean {
        val d = FloatArray(1); android.location.Location.distanceBetween(aLat, aLon, bLat, bLon, d); return d[0] < 400
    }

    /**
     * Keeps the planned trips in step with:
     * - the calendar: every event with an address becomes a trip (arrive when it starts, leave from home or from the
     *   previous event that day); a moved / cancelled event updates or removes its trip;
     * - the fixed weekly trips – a day that already has a calendar trip to the same place at about the same time is skipped.
     * Trips changed or deleted by hand are left alone.
     */
    fun fillWeek(ctx: Context) {
        val app = ctx.applicationContext
        scheduleDaily(app)
        if (filling) return
        val pr = Prefs(app)
        if (templates.isEmpty() && !pr.leaveCal) return
        filling = true
        val main = Handler(Looper.getMainLooper())
        val snapshot = plans
        Thread {
            val now = System.currentTimeMillis()
            val horizon = startOfDay(now) + 8 * 86_400_000L
            val add = mutableListOf<LeavePlan>()
            val drop = mutableListOf<Long>()
            var base = System.currentTimeMillis()
            runCatching {
                // ---- calendar ----
                val evs = calEvents(app, now - 12 * 3600_000L, horizon)
                if (evs != null) {
                    val keys = evs.map { it.key }.toSet()
                    snapshot.filter { it.cal.isNotEmpty() && it.arriveAt > now && it.cal !in keys }.forEach { drop += it.id }
                    val home = pr.homeAddress.takeIf { it.isNotBlank() }?.let { geocodeBlocking(app, it) }
                    evs.forEachIndexed { idx, e ->
                        if (e.begin <= now + 5 * 60_000L || snapshot.any { it.cal == e.key } || (e.key + "@" + startOfDay(e.begin)) in handled) return@forEachIndexed
                        val to = geocodeBlocking(app, e.loc) ?: return@forEachIndexed
                        // start: the previous event with an address that day (ended up to 3 hours before), else home
                        val prev = evs.take(idx).lastOrNull { startOfDay(it.begin) == startOfDay(e.begin) && it.end <= e.begin && e.begin - it.end <= 3 * 3600_000L }
                        val from = prev?.let { p -> geocodeBlocking(app, p.loc)?.let { Triple(p.title, it.first, it.second) } }
                            ?: home?.let { Triple("הבית", it.first, it.second) } ?: return@forEachIndexed
                        if (near(from.second, from.third, to.first, to.second)) return@forEachIndexed
                        val est = runCatching { estimateBlocking(app, from.second, from.third, to.first, to.second, e.begin) }.getOrNull()
                        add += LeavePlan(base++, e.title, to.first, to.second, e.begin, from.second, from.third, from.first,
                            est?.minutes ?: 30, 10, true, 5, System.currentTimeMillis(), est?.source ?: "est", 0L, e.key)
                    }
                }
                // ---- fixed weekly trips ----
                val calPlans = snapshot.filter { it.cal.isNotEmpty() && it.id !in drop } + add
                fun covered(t: LeaveTemplate, at: Long) = calPlans.any { kotlin.math.abs(it.arriveAt - at) <= 90 * 60_000L && near(it.lat, it.lon, t.lat, t.lon) }
                for (d in 0..7) {
                    val c = Calendar.getInstance().apply { timeInMillis = startOfDay(now); add(Calendar.DAY_OF_YEAR, d) }
                    val dow = c.get(Calendar.DAY_OF_WEEK)
                    templates.filter { it.on(c.timeInMillis) }.forEach { t ->
                        val at = (c.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, t.hour); set(Calendar.MINUTE, t.minute) }.timeInMillis
                        val existing = snapshot.filter { it.tpl == t.id && startOfDay(it.arriveAt) == startOfDay(at) }
                        if (covered(t, at)) { existing.forEach { drop += it.id }; return@forEach }   // the calendar has it
                        if (at > now + 5 * 60_000L && hkey(t.id, at) !in handled && existing.isEmpty()) {
                            val e = runCatching { estimateBlocking(app, t.fromLat, t.fromLon, t.lat, t.lon, at) }.getOrNull()
                            add += LeavePlan(base++, t.destName, t.lat, t.lon, at, t.fromLat, t.fromLon, t.fromName,
                                e?.minutes ?: 30, t.bufferMin, t.remind, t.remindBefore, System.currentTimeMillis(), e?.source ?: "est", t.id)
                        }
                    }
                }
            }
            main.post {
                runCatching {
                    drop.forEach { removeQuiet(app, it) }
                    add.forEach { m ->
                        val dup = if (m.cal.isNotEmpty()) plans.any { it.cal == m.cal }
                            else plans.any { it.tpl == m.tpl && startOfDay(it.arriveAt) == startOfDay(m.arriveAt) }
                        if (!dup) put(app, m)
                    }
                }
                filling = false
            }
        }.start()
    }

    /** every night: make the next day's fixed trip */
    private fun scheduleDaily(ctx: Context) = runCatching {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = PendingIntent.getBroadcast(ctx, 7003, Intent(ctx, LeaveWidget::class.java).setAction(LeaveWidget.REFRESH),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        if (templates.isEmpty() && !Prefs(ctx).leaveCal) am.cancel(pi)
        else {
            // nightly; with the calendar also every 2 hours, so moved / new events are picked up
            val night = startOfDay(System.currentTimeMillis()) + 86_400_000L + 5 * 60_000L
            am.setAndAllowWhileIdle(AlarmManager.RTC, if (Prefs(ctx).leaveCal) minOf(night, System.currentTimeMillis() + 2 * 3600_000L) else night, pi)
        }
    }

    private fun persist(ctx: Context) {
        val a = JSONArray()
        plans.forEach { p ->
            a.put(JSONObject().put("id", p.id).put("dest", p.destName).put("lat", p.lat).put("lon", p.lon).put("arrive", p.arriveAt)
                .put("flat", p.fromLat).put("flon", p.fromLon).put("from", p.fromName).put("travel", p.travelMin)
                .put("buffer", p.bufferMin).put("remind", p.remind).put("before", p.remindBefore).put("calc", p.calcAt).put("src", p.source).put("tpl", p.tpl).put("cal", p.cal))
        }
        sp(ctx).edit().putString("plans", a.toString()).apply()
    }

    fun put(ctx: Context, p: LeavePlan) {
        plans = (plans.filterNot { it.id == p.id } + p).sortedBy { it.arriveAt }
        persist(ctx); schedule(ctx, p); LeaveWidget.refresh(ctx)
    }

    /** Deleting (or changing) one trip of a fixed weekly trip only affects that day. */
    fun remove(ctx: Context, id: Long) {
        plans.find { it.id == id }?.let { p ->
            if (p.tpl != 0L) handled += hkey(p.tpl, p.arriveAt)
            if (p.cal.isNotEmpty()) handled += p.cal + "@" + startOfDay(p.arriveAt)
            if (p.tpl != 0L || p.cal.isNotEmpty()) persistTemplates(ctx)
        }
        removeQuiet(ctx, id)
    }

    private fun removeQuiet(ctx: Context, id: Long) {
        plans = plans.filterNot { it.id == id }
        persist(ctx); cancel(ctx, id); LeaveWidget.refresh(ctx)
        runCatching { ctx.getSystemService(NotificationManager::class.java).cancel(noteId(id)) }
    }

    private fun noteId(id: Long) = 6000 + (id % 1000).toInt()

    // ---- traffic allowance: the free route service has no live traffic ----
    /** Rush hours (Sun–Thu 7:00–9:30, 15:30–18:30) get +35%, other times +15%. */
    fun trafficFactor(at: Long): Double {
        val c = Calendar.getInstance().apply { timeInMillis = at }
        val dow = c.get(Calendar.DAY_OF_WEEK)
        val h = c.get(Calendar.HOUR_OF_DAY) + c.get(Calendar.MINUTE) / 60.0
        val workday = dow in Calendar.SUNDAY..Calendar.THURSDAY
        return if (workday && (h in 7.0..9.5 || h in 15.5..18.5)) 1.35 else 1.15
    }

    /**
     * Driving time in minutes from the open OSRM route service (no traffic data), or null if offline.
     * Runs off the main thread; callback on the main thread.
     */
    fun route(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, cb: (Int?, Double?) -> Unit) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val r = routeBlocking(fromLat, fromLon, toLat, toLon)
            main.post { cb(r?.first, r?.second) }
        }.start()
    }

    fun routeBlocking(fromLat: Double, fromLon: Double, toLat: Double, toLon: Double): Pair<Int, Double>? = runCatching {
        val u = URL("https://router.project-osrm.org/route/v1/driving/$fromLon,$fromLat;$toLon,$toLat?overview=false")
        val c = u.openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 10000
        c.setRequestProperty("User-Agent", "CarLauncher/1.0")
        val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
        val r = j.getJSONArray("routes").getJSONObject(0)
        (r.getDouble("duration") / 60.0).roundToInt() to r.getDouble("distance") / 1000.0
    }.getOrNull()

    // ---- Google predicted traffic (Routes API) ----
    /** Drive minutes when leaving at [departAt] with Google's predicted traffic; or an error text. Blocking. */
    fun googleBlocking(key: String, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, departAt: Long): Pair<Int?, String?> = try {
        val dep = maxOf(departAt, System.currentTimeMillis() + 60_000L)
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date(dep))
        fun pt(a: Double, b: Double) = JSONObject().put("location", JSONObject().put("latLng", JSONObject().put("latitude", a).put("longitude", b)))
        val body = JSONObject().put("origin", pt(fromLat, fromLon)).put("destination", pt(toLat, toLon))
            .put("travelMode", "DRIVE").put("routingPreference", "TRAFFIC_AWARE_OPTIMAL")
            .put("departureTime", iso).put("trafficModel", "BEST_GUESS").toString()
        val c = URL("https://routes.googleapis.com/directions/v2:computeRoutes").openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10000; c.readTimeout = 10000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("X-Goog-Api-Key", key)
        c.setRequestProperty("X-Goog-FieldMask", "routes.duration,routes.distanceMeters")
        c.outputStream.use { it.write(body.toByteArray()) }
        if (c.responseCode != 200) {
            val err = runCatching { JSONObject(c.errorStream.bufferedReader().readText()).getJSONObject("error").getString("message") }.getOrNull()
            null to ("גוגל: " + (err ?: "שגיאה ${c.responseCode}"))
        } else {
            val r = JSONObject(c.inputStream.bufferedReader().use { it.readText() }).getJSONArray("routes").getJSONObject(0)
            (r.getString("duration").removeSuffix("s").toDouble() / 60.0).roundToInt().coerceAtLeast(1) to null
        }
    } catch (e: Exception) { null to "גוגל: אין חיבור" }

    data class Estimate(val minutes: Int?, val source: String, val note: String?)

    /** Drive time to arrive by [arrive]: Google predicted traffic when on (two passes to land on the real departure), else the open estimate. */
    fun estimateBlocking(ctx: Context, fromLat: Double, fromLon: Double, toLat: Double, toLon: Double, arrive: Long): Estimate {
        val osrm = routeBlocking(fromLat, fromLon, toLat, toLon)?.first
        val base = osrm?.let { (it * trafficFactor(arrive - it * 60_000L)).roundToInt().coerceAtLeast(1) }
        val p = Prefs(ctx)
        var note: String? = null
        if (p.leaveGoogle) {
            if (p.googleKey.isBlank()) note = "הערכת גוגל לא פעילה – חסר מפתח בהגדרות"
            else {
                val g1 = googleBlocking(p.googleKey, fromLat, fromLon, toLat, toLon, arrive - (base ?: 20) * 60_000L)
                if (g1.first != null) {
                    val g2 = googleBlocking(p.googleKey, fromLat, fromLon, toLat, toLon, arrive - g1.first!! * 60_000L)
                    return Estimate(g2.first ?: g1.first, "google", null)
                }
                note = g1.second
            }
        }
        return Estimate(base, "est", note)
    }

    /** Drive time if leaving right now (for the reminder). */
    fun nowBlocking(ctx: Context, p: LeavePlan): Int? {
        val pr = Prefs(ctx)
        if (pr.leaveGoogle && pr.googleKey.isNotBlank())
            googleBlocking(pr.googleKey, p.fromLat, p.fromLon, p.lat, p.lon, System.currentTimeMillis()).first?.let { return it }
        return routeBlocking(p.fromLat, p.fromLon, p.lat, p.lon)?.first?.let { (it * trafficFactor(System.currentTimeMillis())).roundToInt() }
    }

    /** Opens the destination in Waze (not navigating) – there you can pick "תכנון נסיעה" and Waze gives its own estimate. */
    fun wazePlanIntent(p: LeavePlan): Intent =
        Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=${p.lat},${p.lon}")).setPackage("com.waze").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun showWaze(ctx: Context) = Prefs(ctx).leaveWaze && ctx.installed("com.waze")

    // ---- reminders ----
    private fun alarmIntent(ctx: Context, id: Long, action: String = "fire") =
        PendingIntent.getBroadcast(ctx, (id % 100000).toInt(),
            Intent(ctx, LeaveAlarmReceiver::class.java).setAction(action).putExtra("id", id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    fun canExact(ctx: Context) = Build.VERSION.SDK_INT < 31 || ctx.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    fun schedule(ctx: Context, p: LeavePlan, at: Long = p.departAt - p.remindBefore * 60_000L) {
        cancel(ctx, p.id)
        if (!p.remind || at < System.currentTimeMillis() - 60_000L) return
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(ctx, p.id)
        runCatching {
            if (canExact(ctx)) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    fun cancel(ctx: Context, id: Long) {
        runCatching { ctx.getSystemService(AlarmManager::class.java).cancel(alarmIntent(ctx, id)) }
    }

    fun rescheduleAll(ctx: Context) { load(ctx); plans.forEach { schedule(ctx, it) } }

    /** Opens Waze / Google Maps straight to the destination (used by the notification). */
    fun navIntent(ctx: Context, p: LeavePlan): Intent {
        val waze = Prefs(ctx).navApp == "waze" && ctx.installed("com.waze")
        return (if (waze) Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=${p.lat},${p.lon}&navigate=yes")).setPackage("com.waze")
            else Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${p.lat},${p.lon}")).setPackage("com.google.android.apps.maps"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun notify(ctx: Context, p: LeavePlan, travelNow: Int?) {
        if (Build.VERSION.SDK_INT >= 33 && !ctx.hasPerm(Manifest.permission.POST_NOTIFICATIONS)) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("leave", "תזכורת יציאה", NotificationManager.IMPORTANCE_HIGH))
        val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
        val nav = PendingIntent.getActivity(ctx, noteId(p.id), navIntent(ctx, p), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val snooze = alarmIntent(ctx, p.id, "snooze")
        val text = "הגעה ב-${hm.format(Date(p.arriveAt))}" +
            (travelNow?.let { " · נסיעה משוערת עכשיו ~$it דק׳" } ?: " · נסיעה משוערת ~${p.travelMin} דק׳") +
            " · צא ב-${hm.format(Date(p.departAt))}"
        val n = NotificationCompat.Builder(ctx, "leave")
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("⏰ זמן לצאת ל${p.destName}")
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH).setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(nav)
            .addAction(0, "🧭 נווט עכשיו", nav)
            .addAction(0, "⏱ עוד 5 דק׳", snooze)
            .setAutoCancel(true)
            .build()
        runCatching { nm.notify(noteId(p.id), n) }
    }
}

/** Fires the leave reminder: re-checks the drive time, then notifies. Also handles "5 more minutes". */
class LeaveAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        Leave.load(app)
        val id = intent.getLongExtra("id", 0L)
        val p = Leave.plans.firstOrNull { it.id == id } ?: return
        if (intent.action == "snooze") {
            runCatching { app.getSystemService(NotificationManager::class.java).cancel(6000 + (id % 1000).toInt()) }
            Leave.schedule(app, p, System.currentTimeMillis() + 5 * 60_000L)
            return
        }
        val pending = goAsync()
        Thread {
            runCatching {
                val now = if (p.fromLat != 0.0) Leave.nowBlocking(app, p) else null
                Leave.notify(app, p, now)
            }
            pending.finish()
        }.start()
    }
}

/** Alarms are cleared on reboot – set them again. */
class LeaveBootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) { Leave.rescheduleAll(ctx.applicationContext); LeaveWidget.refresh(ctx.applicationContext); Leave.fillWeek(ctx) }
    }
}

// ---------------- UI ----------------

private val hm get() = SimpleDateFormat("HH:mm", Locale.getDefault())

@Composable
fun LeaveCard(act: MainActivity) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); kotlinx.coroutines.delay(30_000) } }
    val list = Leave.plans.filter { it.arriveAt > now - 15 * 60_000L }.sortedBy { it.departAt }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(CardBg).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("⏰", fontSize = 20.sp); Spacer(Modifier.width(8.dp))
            Text("מתי לצאת", color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
            TextButton(onClick = { act.leaveDraft = LeaveDraft() }) { Text("＋ תכנון יציאה", color = Accent, fontSize = 14.sp) }
        }
        if (list.isEmpty()) Text("מגדירים יעד ושעת הגעה, ומקבלים מתי לצאת ותזכורת", color = TextDim, fontSize = 14.sp)
        // on the home screen only the nearest trip; all of them are in Settings → מתי לצאת
        list.firstOrNull()?.let { LeaveRow(act, it, now) }
        if (list.size > 1) TextButton(onClick = { act.settingsTopic = "leave" }) {
            Text("כל הנסיעות המתוכננות (${list.size}) ›", color = Accent, fontSize = 14.sp)
        }
    }
}

/** One planned trip: name, arrival, when to leave, Waze / navigate / delete. */
@Composable
fun LeaveRow(act: MainActivity, p: LeavePlan, now: Long = System.currentTimeMillis()) {
            val mins = ((p.departAt - now) / 60_000L).toInt()
            val late = mins < 0
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(16.dp)).background(CardBg2).padding(10.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text((if (p.tpl != 0L) "🔁 " else if (p.cal.isNotEmpty()) "📅 " else "") + p.destName, color = TextMain, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${dayWord(p.arriveAt)}הגעה ${hm.format(Date(p.arriveAt))} · נסיעה ~${p.travelMin} דק׳" + if (p.source == "google") " (גוגל)" else "",
                        color = TextDim, fontSize = 13.sp)
                    Text(if (late) "היה צריך לצאת ב-${hm.format(Date(p.departAt))}" else
                        "צא ב-${hm.format(Date(p.departAt))}" + if (mins < 180) " (בעוד ${fmtMins(mins)})" else "",
                        color = if (late) Red else if (mins <= 15) Orange else Green, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                }
                if (Leave.showWaze(act)) RoundBtn(42.dp, CardBg, { runCatching { act.startActivity(Leave.wazePlanIntent(p)) } }) {
                    Text("W", color = Color(0xFF33CCFF), fontSize = 17.sp, fontWeight = FontWeight.Bold)
                }
                RoundBtn(42.dp, CardBg, { act.startActivity(Leave.navIntent(act, p)) }) {
                    Icon(Icons.Filled.LocationOn, "נווט", tint = Color(0xFF33CCFF), modifier = Modifier.size(22.dp))
                }
                RoundBtn(34.dp, Color.Transparent, { Leave.remove(act, p.id) }) {
                    Icon(Icons.Filled.Close, "מחק", tint = TextDim, modifier = Modifier.size(18.dp))
                }
            }
}

private fun fmtMins(m: Int) = if (m >= 60) "${m / 60}:${"%02d".format(m % 60)} ש׳" else "$m דק׳"

private fun dayWord(t: Long): String {
    val d = ((startOfDay(t) - startOfDay(System.currentTimeMillis())) / 86_400_000L).toInt()
    return when (d) { 0 -> ""; 1 -> "מחר · "; else -> SimpleDateFormat("EEEE d.M · ", Locale("he", "IL")).format(Date(t)) }
}

/** A destination candidate shown as a chip. */
private data class Dest(val name: String, val lat: Double = 0.0, val lon: Double = 0.0, val address: String = "")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeavePlannerDialog(act: MainActivity, draft: LeaveDraft) = LeavePlannerDialog(draft) { act.leaveDraft = null }

/** The planner window – also shown on its own from the home-screen widget ([LeaveQuickActivity]). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LeavePlannerDialog(draft: LeaveDraft, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val close = onClose
    val prefs = remember { Prefs(ctx) }
    // destinations: saved places + home / work addresses
    val dests = remember {
        CarStore.places.map { Dest(it.name, it.lat, it.lon) } +
            listOfNotNull(prefs.homeAddress.takeIf { it.isNotBlank() }?.let { Dest("הבית", address = it) },
                prefs.workAddress.takeIf { it.isNotBlank() }?.let { Dest("העבודה", address = it) })
    }
    val isTpl = draft.template
    val te = draft.tplEdit
    var days by remember { mutableStateOf(te?.days ?: emptySet()) }
    var every by remember { mutableIntStateOf(te?.every ?: 1) }
    var startAt by remember { mutableLongStateOf(te?.anchor ?: 0L) }   // 0 = the next one
    var untilAt by remember { mutableLongStateOf(te?.until ?: 0L) }
    var pickUntil by remember { mutableStateOf(false) }
    var dest by remember { mutableStateOf(draft.editOf?.let { Dest(it.destName, it.lat, it.lon) } ?: te?.let { Dest(it.destName, it.lat, it.lon) }) }
    var destText by remember { mutableStateOf(draft.destText) }
    // where the trip starts: null = where I am now
    var origin by remember { mutableStateOf(draft.editOf?.takeIf { it.fromName != "מיקום נוכחי" && it.fromLat != 0.0 }?.let { Dest(it.fromName, it.fromLat, it.fromLon) }
        ?: te?.let { Dest(it.fromName, it.fromLat, it.fromLon) } ?: if (isTpl) dests.firstOrNull { it.name == "הבית" } else null) }
    var originText by remember { mutableStateOf("") }
    // arrival
    val initial = Calendar.getInstance().apply {
        timeInMillis = if (draft.arriveAt > 0) draft.arriveAt else System.currentTimeMillis() + 3600_000L
        if (draft.arriveAt == 0L) { set(Calendar.MINUTE, (get(Calendar.MINUTE) / 15) * 15) }
        if (te != null) { set(Calendar.HOUR_OF_DAY, te.hour); set(Calendar.MINUTE, te.minute) }
    }
    var dayOffset by remember { mutableIntStateOf(((startOfDay(initial.timeInMillis) - startOfDay(System.currentTimeMillis())) / 86_400_000L).toInt().coerceIn(0, 6)) }
    var hh by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("%02d".format(initial.get(Calendar.HOUR_OF_DAY)))) }
    var mm by remember { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("%02d".format(initial.get(Calendar.MINUTE)))) }
    var buffer by remember { mutableIntStateOf(draft.editOf?.bufferMin ?: te?.bufferMin ?: 10) }
    var remind by remember { mutableStateOf(draft.editOf?.remind ?: te?.remind ?: true) }
    var before by remember { mutableIntStateOf(draft.editOf?.remindBefore ?: te?.remindBefore ?: 5) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<LeavePlan?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun arriveAt(): Long = Calendar.getInstance().apply {
        timeInMillis = startOfDay(System.currentTimeMillis()); add(Calendar.DAY_OF_YEAR, dayOffset)
        set(Calendar.HOUR_OF_DAY, (hh.text.toIntOrNull() ?: 0).coerceIn(0, 23)); set(Calendar.MINUTE, (mm.text.toIntOrNull() ?: 0).coerceIn(0, 59))
    }.timeInMillis

    var saveAfter by remember { mutableStateOf(false) }
    fun saveTrip() { result?.let { draft.editOf?.let { old -> Leave.remove(ctx, old.id) }; Leave.put(ctx, it) }; close() }
    LaunchedEffect(result, error) {
        if (saveAfter && result != null) { saveAfter = false; saveTrip() }
        if (error != null) saveAfter = false
    }

    fun calculate() {
        error = null; result = null; note = null; busy = true
        val arrive = arriveAt()
        val name = dest?.name ?: destText.trim()
        fun withDest(lat: Double, lon: Double) {
            // the start: a chosen place / typed address, or the current location
            fun withFrom(cb: (Double, Double, String) -> Unit) {
                val o = origin
                when {
                    o != null && o.lat != 0.0 -> cb(o.lat, o.lon, o.name)
                    o != null || originText.isNotBlank() -> {
                        val addr = o?.address ?: originText.trim()
                        geocode(ctx, addr) { a, b ->
                            if (a == null || b == null) { busy = false; error = "כתובת המוצא לא נמצאה" } else cb(a, b, o?.name ?: addr)
                        }
                    }
                    else -> currentLocation(ctx) { here ->
                        if (here == null) { busy = false; error = "לא התקבל מיקום נוכחי – בדוק שה-GPS דולק" }
                        else cb(here.latitude, here.longitude, "מיקום נוכחי")
                    }
                }
            }
            withFrom { fLat, fLon, fName ->
                val here = object { val latitude = fLat; val longitude = fLon }
                val main = Handler(Looper.getMainLooper())
                Thread {
                    val e = Leave.estimateBlocking(ctx, here.latitude, here.longitude, lat, lon, arrive)
                    main.post {
                        busy = false; note = e.note
                        val travel = e.minutes
                        if (travel == null) { error = "לא הצלחתי לחשב מסלול – בדוק את החיבור לאינטרנט"; return@post }
                        result = LeavePlan(System.currentTimeMillis(), name, lat, lon, arrive, here.latitude, here.longitude, fName,
                            travel, buffer, remind, before, System.currentTimeMillis(), e.source)
                    }
                }.start()
            }
        }
        val d = dest
        when {
            d != null && d.lat != 0.0 -> withDest(d.lat, d.lon)
            else -> {
                val addr = d?.address ?: destText.trim()
                geocode(ctx, addr) { lat, lon ->
                    if (lat == null || lon == null) { busy = false; error = "הכתובת לא נמצאה" } else withDest(lat, lon)
                }
            }
        }
    }

    /** fixed trip: find both places, then save it */
    fun saveTemplate() {
        error = null; busy = true
        fun place(d: Dest?, text: String, cb: (String, Double, Double) -> Unit) {
            if (d != null && d.lat != 0.0) cb(d.name, d.lat, d.lon)
            else { val a = d?.address ?: text.trim(); geocode(ctx, a) { la, lo -> if (la == null || lo == null) { busy = false; error = "הכתובת \"$a\" לא נמצאה" } else cb(d?.name ?: a, la, lo) } }
        }
        place(origin, originText) { fn, fla, flo ->
            place(dest, destText) { dn, la, lo ->
                busy = false
                Leave.putTemplate(ctx, LeaveTemplate(te?.id ?: System.currentTimeMillis(), days, dn, la, lo, fn, fla, flo,
                    (hh.text.toIntOrNull() ?: 0).coerceIn(0, 23), (mm.text.toIntOrNull() ?: 0).coerceIn(0, 59), buffer, remind, before,
                    every, when {
                        startAt > 0 -> startAt
                        // "the next one": the alternate weeks count from the coming chosen day
                        every > 1 -> Calendar.getInstance().apply { timeInMillis = startOfDay(System.currentTimeMillis())
                            while (get(Calendar.DAY_OF_WEEK) !in days) add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
                        else -> 0L
                    }, untilAt))
                close()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        containerColor = CardBg,
        title = { Text(if (isTpl) "🔁 נסיעה קבועה" else "⏰ מתי לצאת", color = TextMain) },
        text = {
            Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("יוצאים מ…", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!isTpl) FilterChip(origin == null && originText.isBlank(), { origin = null; originText = ""; result = null }, label = { Text("📍 מיקום נוכחי") })
                    dests.forEach { d -> FilterChip(origin == d, { origin = if (origin == d) null else d; originText = ""; result = null }, label = { Text(d.name) }) }
                }
                // a place that isn't one of the chips (e.g. when changing a trip) shows here, and can be typed over
                val customOrigin = origin?.takeIf { o -> dests.none { it == o } }
                OutlinedTextField(customOrigin?.name ?: if (origin != null) "" else originText, { originText = it; origin = null; result = null },
                    label = { Text("או כתובת מוצא") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Text("יעד", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (dests.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    dests.forEach { d -> FilterChip(dest == d, { dest = if (dest == d) null else d; result = null }, label = { Text(d.name) }) }
                }
                val customDest = dest?.takeIf { d -> dests.none { it == d } }
                OutlinedTextField(customDest?.name ?: if (dest != null) "" else destText, { destText = it; dest = null; result = null },
                    label = { Text("או כתובת (רחוב, מספר, עיר)") }, singleLine = true, modifier = Modifier.fillMaxWidth())

                Text(if (isTpl) "באילו ימים, ושעת הגעה" else "שעת הגעה", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                if (isTpl) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf("א׳", "ב׳", "ג׳", "ד׳", "ה׳", "ו׳", "ש׳").forEachIndexed { i, n ->
                        val dw = Calendar.SUNDAY + i
                        FilterChip(dw in days, { days = if (dw in days) days - dw else days + dw }, label = { Text(n) })
                    }
                }
                if (isTpl) {
                    // how often: every week / every 2, 3, 4 weeks – and from which date (e.g. alternate Sundays from home / from my partner's)
                    Text("תדירות", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(1 to "כל שבוע", 2 to "כל שבועיים", 3 to "כל 3 שבועות", 4 to "כל 4 שבועות").forEach { (n, l) ->
                            FilterChip(every == n, { every = n }, label = { Text(l) })
                        }
                    }
                    if (days.isNotEmpty()) {
                        Text(if (every > 1) "מתחיל ב… (מכאן כל ${if (every == 2) "שבועיים" else "$every שבועות"})" else "מתחיל ב…",
                            color = TextDim, fontSize = 13.sp)
                        // the next dates that fall on the chosen days
                        val next = remember(days) {
                            val l = mutableListOf<Long>(); val c = Calendar.getInstance().apply { timeInMillis = startOfDay(System.currentTimeMillis()) }
                            while (l.size < 8) { if (c.get(Calendar.DAY_OF_WEEK) in days) l += c.timeInMillis; c.add(Calendar.DAY_OF_YEAR, 1) }
                            l
                        }
                        val df = SimpleDateFormat("EEE d.M", Locale("he", "IL"))
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(startAt == 0L, { startAt = 0L }, label = { Text("הקרוב") })
                            next.forEach { d -> FilterChip(startOfDay(startAt) == d, { startAt = d }, label = { Text(df.format(Date(d))) }) }
                            if (startAt > 0 && next.none { it == startOfDay(startAt) }) FilterChip(true, {}, label = { Text(df.format(Date(startAt))) })
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("עד תאריך: ", color = TextDim, fontSize = 13.sp)
                        TextButton(onClick = { pickUntil = true }) {
                            Text(if (untilAt > 0) SimpleDateFormat("d.M.yyyy", Locale.getDefault()).format(Date(untilAt)) else "ללא סיום", color = Accent)
                        }
                        if (untilAt > 0) TextButton(onClick = { untilAt = 0L }) { Text("✕", color = TextDim) }
                    }
                    if (pickUntil) {
                        val st = rememberDatePickerState(initialSelectedDateMillis = if (untilAt > 0) untilAt else System.currentTimeMillis() + 30 * 86_400_000L)
                        DatePickerDialog(onDismissRequest = { pickUntil = false },
                            confirmButton = { TextButton(onClick = {
                                st.selectedDateMillis?.let { utc ->
                                    // the picker gives UTC midnight; keep the same calendar date locally
                                    val u = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply { timeInMillis = utc }
                                    untilAt = Calendar.getInstance().apply { clear(); set(u.get(Calendar.YEAR), u.get(Calendar.MONTH), u.get(Calendar.DAY_OF_MONTH)) }.timeInMillis
                                }
                                pickUntil = false
                            }) { Text("אישור") } },
                            dismissButton = { TextButton(onClick = { pickUntil = false }) { Text("ביטול") } }) { DatePicker(st) }
                    }
                }
                if (!isTpl) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    (0..6).forEach { d ->
                        val label = when (d) { 0 -> "היום"; 1 -> "מחר"; else -> SimpleDateFormat("EEE d.M", Locale("he", "IL"))
                            .format(Date(System.currentTimeMillis() + d * 86_400_000L)) }
                        FilterChip(dayOffset == d, { dayOffset = d; result = null }, label = { Text(label) })
                    }
                }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        // tap the hours → number pad; after 2 digits (or 3–9) the minutes are selected; after 2 digits the pad closes
                        val minFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                        // right after a field gets focus, the tap itself moves the cursor – keep everything selected so typing replaces it
                        var selH by remember { mutableStateOf(false) }
                        var selM by remember { mutableStateOf(false) }
                        val focus = androidx.compose.ui.platform.LocalFocusManager.current
                        val num = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword)
                        val big = androidx.compose.ui.text.TextStyle(fontSize = 34.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = TextMain)
                        fun all(v: androidx.compose.ui.text.input.TextFieldValue) = v.copy(selection = androidx.compose.ui.text.TextRange(0, v.text.length))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(hh, { v ->
                                // a tap only moves the cursor/selection – no typing, so don't jump to the minutes
                                if (v.text == hh.text) { hh = if (selH) all(hh) else v; selH = false; return@OutlinedTextField }
                                selH = false
                                val t = v.text.filter { it.isDigit() }.let { d -> if (d.length > 2) d.takeLast(1) else d }   // typing over a full field starts it again
                                hh = v.copy(text = t, selection = androidx.compose.ui.text.TextRange(t.length)); result = null
                                if (t.length == 2 || (t.length == 1 && t[0] > '2')) {
                                    if (t.length == 1) hh = hh.copy(text = "0$t", selection = androidx.compose.ui.text.TextRange(2))
                                    mm = all(mm); selM = false; minFocus.requestFocus()
                                }
                            }, textStyle = big, singleLine = true, keyboardOptions = num,
                                modifier = Modifier.width(92.dp).onFocusChanged { if (it.isFocused) { hh = all(hh); selH = true } })
                            Text(" : ", color = TextMain, fontSize = 34.sp)
                            OutlinedTextField(mm, { v ->
                                if (v.text == mm.text) { mm = if (selM) all(mm) else v; selM = false; return@OutlinedTextField }
                                selM = false
                                val t = v.text.filter { it.isDigit() }.let { d -> if (d.length > 2) d.takeLast(1) else d }   // typing over a full field starts it again
                                mm = v.copy(text = t, selection = androidx.compose.ui.text.TextRange(t.length)); result = null
                                if (t.length == 2) focus.clearFocus()
                            }, textStyle = big, singleLine = true, keyboardOptions = num,
                                modifier = Modifier.width(92.dp).focusRequester(minFocus).onFocusChanged {
                                    if (it.isFocused) { mm = all(mm); selM = true }
                                    else if (mm.text.length == 1) mm = mm.copy(text = "0" + mm.text)
                                })
                        }
                    }
                }

                Text("מרווח ביטחון", color = TextMain, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(0, 5, 10, 15, 20, 30).forEach { b -> FilterChip(buffer == b, { buffer = b; result = result?.copy(bufferMin = b) }, label = { Text("$b דק׳") }) }
                }
                ToggleRow("תזכורת ליציאה", remind) { remind = it; result = result?.copy(remind = it) }
                if (remind) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("כמה לפני:", color = TextDim, fontSize = 13.sp)
                    listOf(0, 5, 10, 15, 30).forEach { b ->
                        FilterChip(before == b, { before = b; result = result?.copy(remindBefore = b) }, label = { Text(if (b == 0) "בזמן" else "$b דק׳") })
                    }
                }
                if (remind && !Leave.canExact(ctx)) Text("לתזכורת בדיוק בזמן: הקש כאן ואשר \"התראות ותזכורות\"", color = Accent, fontSize = 13.sp,
                    modifier = Modifier.clickable {
                        runCatching { ctx.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${ctx.packageName}"))) }
                    })

                if (!isTpl) Button(onClick = { calculate() }, enabled = !busy && (dest != null || destText.isNotBlank()),
                    modifier = Modifier.fillMaxWidth()) { Text("חשב מתי לצאת") }
                if (isTpl) Text("בכל יום שבחרת הנסיעה נוצרת לבד, עם חישוב זמן היציאה ותזכורת. ביום שהלו״ז משתנה אפשר לשנות או למחוק רק את הנסיעה של אותו יום.",
                    color = TextDim, fontSize = 13.sp)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = Red, fontSize = 14.sp) }
                note?.let { Text(it, color = Orange, fontSize = 13.sp) }
                result?.let { r ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CardBg2).padding(12.dp)) {
                        Text("צא ב-${hm.format(Date(r.departAt))}", color = Green, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text(if (r.source == "google") "נסיעה צפויה לפי גוגל (עם התנועה הצפויה) ~${r.travelMin} דק׳ + ${r.bufferMin} דק׳ מרווח"
                            else "נסיעה משוערת ~${r.travelMin} דק׳ (כולל תוספת לעומס) + ${r.bufferMin} דק׳ מרווח", color = TextDim, fontSize = 13.sp)
                        Text("יציאה מ: ${r.fromName}", color = TextDim, fontSize = 13.sp)
                        if (Leave.showWaze(ctx)) TextButton(onClick = { runCatching { ctx.startActivity(Leave.wazePlanIntent(r)) } }) {
                            Text("🚗 בדוק ותכנן בוויז", color = Accent, fontSize = 14.sp)
                        }
                        if (r.departAt < System.currentTimeMillis()) Text("כדאי לצאת כבר עכשיו!", color = Red, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        else if (r.remind) Text("תזכורת תישלח ב-${hm.format(Date(r.departAt - r.remindBefore * 60_000L))}", color = TextDim, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            if (isTpl) Button(enabled = !busy && days.isNotEmpty() && (dest != null || destText.isNotBlank()) && (origin != null || originText.isNotBlank()),
                onClick = { saveTemplate() }) { Text("שמור") }
            // "שמור" also works before "חשב": it calculates first, then saves
            else Button(enabled = !busy && (result != null || dest != null || destText.isNotBlank()), onClick = {
                if (result != null) saveTrip() else { saveAfter = true; calculate() }
            }) { Text("שמור") }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("ביטול") } },
    )
}


// ---------------- home-screen widget: one button that opens the planner as a small window ----------------

/** The planner on its own, over the home screen (transparent activity, no need to open driving mode). */
class LeaveQuickActivity : androidx.activity.ComponentActivity() {
    override fun onCreate(savedInstanceState: android.os.Bundle?) {
        super.onCreate(savedInstanceState)
        Look.load(this); Leave.load(this); CarStore.load(this)
        setContent {
            val scheme = if (Look.palette.light) lightColorScheme(primary = Accent, background = Bg, surface = CardBg)
                else darkColorScheme(primary = Accent, background = Bg, surface = CardBg)
            MaterialTheme(colorScheme = scheme) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    // a trip is planned → small menu (navigate / new / change); none → straight to the planner
                    var draft by remember { mutableStateOf(if (Leave.plans.none { it.arriveAt > System.currentTimeMillis() }) LeaveDraft() else null) }
                    val d = draft
                    if (d != null) LeavePlannerDialog(d) { finish() }
                    else LeaveMenu(this, { draft = it }) { finish() }
                }
            }
        }
    }
}

class LeaveWidget : android.appwidget.AppWidgetProvider() {
    companion object {
        const val REFRESH = "com.ilan.carlauncher.LEAVE_WIDGET_REFRESH"
        /** Redraws every "מתי לצאת" widget: the next planned trip (day + leaving time), or the clock when there is none. */
        fun refresh(ctx: Context) {
            val app = ctx.applicationContext
            val mgr = android.appwidget.AppWidgetManager.getInstance(app)
            val ids = mgr.getAppWidgetIds(android.content.ComponentName(app, LeaveWidget::class.java))
            if (ids.isNotEmpty()) LeaveWidget().onUpdate(app, mgr, ids)
        }
    }

    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == REFRESH) refresh(ctx) else super.onReceive(ctx, intent)
    }

    override fun onUpdate(ctx: Context, mgr: android.appwidget.AppWidgetManager, ids: IntArray) {
        Leave.load(ctx); Leave.fillWeek(ctx)
        val now = System.currentTimeMillis()
        val next = Leave.plans.filter { it.arriveAt > now }.minByOrNull { it.departAt }
        val dayTxt = next?.let { p ->
            when (((startOfDay(p.departAt) - startOfDay(now)) / 86_400_000L).toInt()) {
                0 -> "היום"; 1 -> "מחר"
                else -> SimpleDateFormat("EEE d.M", Locale("he", "IL")).format(Date(p.departAt))
            }
        }
        // redraw again when the trip is over, and at midnight ("מחר" → "היום")
        runCatching {
            val am = ctx.getSystemService(AlarmManager::class.java)
            val pi = PendingIntent.getBroadcast(ctx, 7002, Intent(ctx, LeaveWidget::class.java).setAction(REFRESH),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            if (next == null) am.cancel(pi)
            else am.setAndAllowWhileIdle(AlarmManager.RTC, minOf(next.arriveAt + 60_000L, startOfDay(now) + 86_400_000L + 60_000L), pi)
        }
        val pi = PendingIntent.getActivity(ctx, 7001,
            Intent(ctx, LeaveQuickActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ids.forEach { id ->
            val v = android.widget.RemoteViews(ctx.packageName, R.layout.widget_leave)
            v.setOnClickPendingIntent(R.id.leave_btn, pi)
            if (next == null) {
                v.setViewVisibility(R.id.leave_clock, android.view.View.VISIBLE)
                v.setViewVisibility(R.id.leave_plan, android.view.View.GONE)
            } else {
                v.setViewVisibility(R.id.leave_clock, android.view.View.GONE)
                v.setViewVisibility(R.id.leave_plan, android.view.View.VISIBLE)
                v.setTextViewText(R.id.leave_day, dayTxt)
                v.setTextViewText(R.id.leave_time, SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(next.departAt)))
            }
            mgr.updateAppWidget(id, v)
        }
    }
}


/** Widget tap when a trip is planned. */
@Composable
private fun LeaveMenu(ctx: Context, openPlanner: (LeaveDraft) -> Unit, close: () -> Unit) {
    val now = System.currentTimeMillis()
    val p = Leave.plans.filter { it.arriveAt > now }.minByOrNull { it.departAt } ?: run { openPlanner(LeaveDraft()); return }
    val day = when (((startOfDay(p.departAt) - startOfDay(now)) / 86_400_000L).toInt()) {
        0 -> "היום"; 1 -> "מחר"; else -> SimpleDateFormat("EEEE d.M", Locale("he", "IL")).format(Date(p.departAt))
    }
    val f = SimpleDateFormat("HH:mm", Locale.getDefault())
    var confirmDelete by remember { mutableStateOf(false) }
    @Composable fun Item(icon: String, text: String, color: Color = TextMain, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(CardBg2).clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(icon, fontSize = 20.sp); Spacer(Modifier.width(10.dp))
            Text(text, color = color, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    AlertDialog(
        onDismissRequest = close,
        containerColor = CardBg,
        title = {
            Column {
                Text("⏰ ${p.destName}", color = TextMain, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("$day · יציאה ${f.format(Date(p.departAt))} · הגעה ${f.format(Date(p.arriveAt))}", color = TextDim, fontSize = 14.sp)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Item("🧭", "נווט ל${p.destName} בוויז") {
                    val waze = Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=${p.lat},${p.lon}&navigate=yes"))
                        .setPackage("com.waze").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    runCatching { ctx.startActivity(waze) }.onFailure { runCatching { ctx.startActivity(Leave.navIntent(ctx, p)) } }
                    close()
                }
                Item("＋", "תכנון נסיעה חדשה") { openPlanner(LeaveDraft()) }
                Item("✏️", "שנה את התכנון") { openPlanner(LeaveDraft(p.destName, p.arriveAt, editOf = p)) }
                if (!confirmDelete) Item("🗑", "מחק את הנסיעה", Red) { confirmDelete = true }
                else Item("🗑", "למחוק את הנסיעה ל${p.destName}? הקש לאישור", Red) { Leave.remove(ctx, p.id); close() }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("סגור") } },
    )
}
