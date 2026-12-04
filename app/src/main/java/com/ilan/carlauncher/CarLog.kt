package com.ilan.carlauncher

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar

// ---------- trip log + car management: data ----------

/** One drive. km is measured by GPS (or typed in for a manual trip). */
data class Trip(
    val id: Long, val start: Long, val end: Long, val km: Double,
    val from: String = "", val to: String = "",
    val fromLat: Double = 0.0, val fromLon: Double = 0.0, val toLat: Double = 0.0, val toLon: Double = 0.0,
    val work: Boolean = false, val note: String = "", val car: String = "", val manual: Boolean = false,
)

/** A saved place (home, each workplace...). Trips that start or end at a "work" place are marked as work trips. */
data class Place(val name: String, val lat: Double, val lon: Double, val work: Boolean)

/** Something the car needs on a date and/or at a mileage (test, insurance, service...). 0 = not set. */
data class CarItem(
    val id: Long, val title: String, val emoji: String,
    val dueDate: Long = 0L, val dueKm: Int = 0,
    val everyMonths: Int = 12, val everyKm: Int = 0,
)

data class Fuel(val time: Long, val liters: Double, val price: Double, val odo: Int, val full: Boolean = true)

data class CarInfo(val name: String = "", val plate: String = "", val odoBase: Int = 0, val odoBaseAt: Long = 0L)

/** Status of a car item: 2 overdue, 1 soon (30 days / 1,000 km), 0 ok, -1 nothing set. */
fun itemStatus(i: CarItem, odo: Int, now: Long = System.currentTimeMillis()): Int {
    var s = -1
    if (i.dueDate > 0) s = maxOf(s, when { i.dueDate < now -> 2; i.dueDate - now < 30L * 86_400_000 -> 1; else -> 0 })
    if (i.dueKm > 0 && odo > 0) s = maxOf(s, when { odo >= i.dueKm -> 2; i.dueKm - odo <= 1000 -> 1; else -> 0 })
    return s
}

fun itemDueText(i: CarItem, odo: Int, now: Long = System.currentTimeMillis()): String {
    val parts = mutableListOf<String>()
    if (i.dueDate > 0) {
        val days = Math.floorDiv(i.dueDate - startOfDay(now), 86_400_000L).toInt()
        parts += when {
            days < 0 -> "באיחור של ${-days} ימים"
            days == 0 -> "היום"
            days == 1 -> "מחר"
            days < 60 -> "בעוד $days ימים"
            else -> "ב-" + java.text.SimpleDateFormat("d.M.yy", java.util.Locale.getDefault()).format(java.util.Date(i.dueDate))
        }
    }
    if (i.dueKm > 0) {
        parts += if (odo <= 0) "ב-${fmtInt(i.dueKm)} ק״מ"
        else if (odo >= i.dueKm) "עבר ${fmtInt(odo - i.dueKm)} ק״מ" else "בעוד ${fmtInt(i.dueKm - odo)} ק״מ"
    }
    return if (parts.isEmpty()) "לא הוגדר מועד" else parts.joinToString(" · ")
}

fun startOfDay(t: Long): Long = Calendar.getInstance().apply {
    timeInMillis = t; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
}.timeInMillis

fun fmtInt(n: Int): String = String.format(java.util.Locale.US, "%,d", n)
fun fmtKm(km: Double): String = if (km >= 100) String.format(java.util.Locale.US, "%,.0f", km) else String.format(java.util.Locale.US, "%.1f", km)

/** Month key like 2026*12+11 (December 2026 = month index 11). */
fun monthKey(t: Long): Int { val c = Calendar.getInstance().apply { timeInMillis = t }; return c.get(Calendar.YEAR) * 12 + c.get(Calendar.MONTH) }

val HE_MONTHS = listOf("ינואר", "פברואר", "מרץ", "אפריל", "מאי", "יוני", "יולי", "אוגוסט", "ספטמבר", "אוקטובר", "נובמבר", "דצמבר")
fun monthLabel(key: Int) = "${HE_MONTHS[key % 12]} ${key / 12}"

/** The live trip while it is being recorded (kept in memory + saved, so it survives a restart of the service). */
data class ActiveTrip(val start: Long, val km: Double, val lat: Double, val lon: Double,
                      val lastLat: Double, val lastLon: Double, val lastUpdate: Long, val car: String)

/** Everything lives in one JSON file. Compose state, so the screens update while the service writes. */
object CarStore {
    var trips by mutableStateOf<List<Trip>>(emptyList())
    var places by mutableStateOf<List<Place>>(emptyList())
    var items by mutableStateOf<List<CarItem>>(emptyList())
    var fuel by mutableStateOf<List<Fuel>>(emptyList())
    var info by mutableStateOf(CarInfo())
    var active by mutableStateOf<ActiveTrip?>(null)
    /** Record trips automatically when the car's Bluetooth connects */
    var autoTrack by mutableStateOf(true)
    var lastAlertDay by mutableStateOf(0L)

    private var loaded = false
    private fun file(ctx: Context) = File(ctx.applicationContext.filesDir, "carlog.json")

    /** Time of the last local change (for cloud sync) */
    var modified = 0L

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val f = file(ctx)
        if (!f.exists()) { items = defaultItems(); return }
        runCatching { applyJson(JSONObject(f.readText()), keepActive = false) }
    }

    /** Replaces everything with the content of [o] (file restore / cloud). The live trip is kept unless [keepActive] is false. */
    fun applyJson(o: JSONObject, keepActive: Boolean = true) {
        autoTrack = o.optBoolean("autoTrack", true)
        lastAlertDay = o.optLong("lastAlertDay", 0L)
        modified = o.optLong("modified", 0L)
        info = o.optJSONObject("info")?.let { CarInfo(it.optString("name"), it.optString("plate"), it.optInt("odoBase"), it.optLong("odoBaseAt")) } ?: CarInfo()
        trips = o.optJSONArray("trips").objs().map {
            Trip(it.getLong("id"), it.getLong("start"), it.getLong("end"), it.optDouble("km", 0.0),
                it.optString("from"), it.optString("to"), it.optDouble("fromLat", 0.0), it.optDouble("fromLon", 0.0),
                it.optDouble("toLat", 0.0), it.optDouble("toLon", 0.0), it.optBoolean("work"), it.optString("note"),
                it.optString("car"), it.optBoolean("manual"))
        }.sortedByDescending { it.start }
        places = o.optJSONArray("places").objs().map { Place(it.getString("name"), it.getDouble("lat"), it.getDouble("lon"), it.optBoolean("work")) }
        items = o.optJSONArray("items").objs().map {
            CarItem(it.getLong("id"), it.optString("title"), it.optString("emoji", "🔧"), it.optLong("dueDate"), it.optInt("dueKm"),
                it.optInt("everyMonths", 12), it.optInt("everyKm"))
        }
        fuel = o.optJSONArray("fuel").objs().map {
            Fuel(it.getLong("time"), it.optDouble("liters", 0.0), it.optDouble("price", 0.0), it.optInt("odo"), it.optBoolean("full", true))
        }.sortedByDescending { it.time }
        if (!keepActive) active = o.optJSONObject("active")?.let {
            ActiveTrip(it.getLong("start"), it.optDouble("km", 0.0), it.optDouble("lat", 0.0), it.optDouble("lon", 0.0),
                it.optDouble("lastLat", 0.0), it.optDouble("lastLon", 0.0), it.optLong("lastUpdate"), it.optString("car"))
        }
    }

    /** Both sides changed since the last sync: keep everything from both (trips, fuel, places, reminders), local wins on conflicts. */
    fun mergeJson(o: JSONObject) {
        val mine = toJson()
        applyJson(o)
        val theirs = Triple(trips, fuel, Pair(places, items))
        val theirInfo = info
        applyJson(mine)
        trips = (trips + theirs.first.filter { t -> trips.none { it.id == t.id } }).sortedByDescending { it.start }
        fuel = (fuel + theirs.second.filter { f -> fuel.none { it.time == f.time } }).sortedByDescending { it.time }
        places = places + theirs.third.first.filter { p -> places.none { it.name == p.name } }
        items = items + theirs.third.second.filter { i -> items.none { it.id == i.id } }
        if (theirInfo.odoBaseAt > info.odoBaseAt) info = info.copy(odoBase = theirInfo.odoBase, odoBaseAt = theirInfo.odoBaseAt)
    }

    fun toJson(): JSONObject {
        val o = JSONObject()
        o.put("autoTrack", autoTrack).put("lastAlertDay", lastAlertDay).put("modified", modified)
        o.put("info", JSONObject().put("name", info.name).put("plate", info.plate).put("odoBase", info.odoBase).put("odoBaseAt", info.odoBaseAt))
        o.put("trips", JSONArray().also { a -> trips.forEach { t ->
            a.put(JSONObject().put("id", t.id).put("start", t.start).put("end", t.end).put("km", t.km)
                .put("from", t.from).put("to", t.to).put("fromLat", t.fromLat).put("fromLon", t.fromLon)
                .put("toLat", t.toLat).put("toLon", t.toLon).put("work", t.work).put("note", t.note)
                .put("car", t.car).put("manual", t.manual))
        } })
        o.put("places", JSONArray().also { a -> places.forEach { p ->
            a.put(JSONObject().put("name", p.name).put("lat", p.lat).put("lon", p.lon).put("work", p.work)) } })
        o.put("items", JSONArray().also { a -> items.forEach { i ->
            a.put(JSONObject().put("id", i.id).put("title", i.title).put("emoji", i.emoji).put("dueDate", i.dueDate)
                .put("dueKm", i.dueKm).put("everyMonths", i.everyMonths).put("everyKm", i.everyKm)) } })
        o.put("fuel", JSONArray().also { a -> fuel.forEach { f ->
            a.put(JSONObject().put("time", f.time).put("liters", f.liters).put("price", f.price).put("odo", f.odo).put("full", f.full)) } })
        active?.let { t ->
            o.put("active", JSONObject().put("start", t.start).put("km", t.km).put("lat", t.lat).put("lon", t.lon)
                .put("lastLat", t.lastLat).put("lastLon", t.lastLon).put("lastUpdate", t.lastUpdate).put("car", t.car))
        }
        return o
    }

    /**
     * Writes the file. [touch] marks a local change (cloud sync pushes it a few seconds later);
     * [sync] = false for the frequent saves of the live trip, which are pushed when the trip ends.
     */
    fun save(ctx: Context, touch: Boolean = true, sync: Boolean = true) {
        if (touch) modified = System.currentTimeMillis()
        val o = toJson()
        runCatching {
            val f = file(ctx)
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(o.toString())
            tmp.renameTo(f)
        }
        if (touch && sync) CloudSync.schedule(ctx)
    }

    private fun JSONArray?.objs(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

    fun defaultItems(): List<CarItem> {
        val t = System.currentTimeMillis()
        return listOf(
            CarItem(t + 1, "טסט", "📋", everyMonths = 12),
            CarItem(t + 2, "ביטוח חובה", "🛡", everyMonths = 12),
            CarItem(t + 3, "ביטוח מקיף", "🛡", everyMonths = 12),
            CarItem(t + 4, "טיפול תקופתי", "🔧", everyMonths = 12, everyKm = 15000),
        )
    }

    /** Odometer now = last reading + km recorded since then (incl. the live trip). 0 if never set. */
    fun odometer(): Int {
        val i = info
        if (i.odoBase <= 0) return 0
        val since = trips.filter { it.start >= i.odoBaseAt }.sumOf { it.km } + (active?.km ?: 0.0)
        return i.odoBase + since.toInt()
    }

    fun setOdometer(ctx: Context, km: Int, at: Long = System.currentTimeMillis()) {
        info = info.copy(odoBase = km, odoBaseAt = at); save(ctx)
    }

    fun upsertTrip(ctx: Context, t: Trip) {
        trips = (trips.filterNot { it.id == t.id } + t).sortedByDescending { it.start }; save(ctx)
    }
    fun deleteTrip(ctx: Context, id: Long) { trips = trips.filterNot { it.id == id }; save(ctx) }

    fun upsertItem(ctx: Context, i: CarItem) {
        val idx = items.indexOfFirst { it.id == i.id }
        items = if (idx >= 0) items.mapIndexed { j, x -> if (j == idx) i else x } else items + i
        save(ctx)
    }
    fun deleteItem(ctx: Context, id: Long) { items = items.filterNot { it.id == id }; save(ctx) }

    /** "Done": the next due date / mileage moves forward by the item's interval, from today / the current odometer. */
    fun markDone(ctx: Context, i: CarItem) {
        val now = System.currentTimeMillis()
        val odo = odometer()
        val nextDate = if (i.everyMonths > 0) Calendar.getInstance().apply { timeInMillis = now; add(Calendar.MONTH, i.everyMonths) }.timeInMillis else 0L
        val nextKm = if (i.everyKm > 0 && odo > 0) odo + i.everyKm else 0
        upsertItem(ctx, i.copy(dueDate = nextDate, dueKm = nextKm))
    }

    fun addFuel(ctx: Context, f: Fuel) {
        fuel = (fuel + f).sortedByDescending { it.time }
        // a pump reading is the most accurate odometer we get
        if (f.odo > 0 && f.time >= info.odoBaseAt) info = info.copy(odoBase = f.odo, odoBaseAt = f.time)
        save(ctx)
    }
    fun deleteFuel(ctx: Context, f: Fuel) { fuel = fuel.filterNot { it == f }; save(ctx) }

    /** Average km per litre over the full-tank fill-ups that have an odometer reading (needs at least two). */
    fun consumption(): Double? {
        val fulls = fuel.filter { it.full && it.odo > 0 }.sortedBy { it.time }
        if (fulls.size < 2) return null
        val first = fulls.first(); val last = fulls.last()
        val litres = fuel.filter { it.time > first.time && it.time <= last.time }.sumOf { it.liters }
        if (litres <= 0) return null
        return (last.odo - first.odo) / litres
    }

    fun placeAt(lat: Double, lon: Double, radius: Float = 300f): Place? {
        if (lat == 0.0 && lon == 0.0) return null
        val d = FloatArray(1)
        return places.minByOrNull { Location.distanceBetween(lat, lon, it.lat, it.lon, d); d[0] }
            ?.takeIf { Location.distanceBetween(lat, lon, it.lat, it.lon, d); d[0] <= radius }
    }

    fun savePlaces(ctx: Context, list: List<Place>) { places = list; save(ctx) }

    fun monthTrips(key: Int) = trips.filter { monthKey(it.start) == key }

    /** Plain-text monthly report (for travel reimbursement), shared via the share sheet. */
    fun report(key: Int): String {
        val list = monthTrips(key).sortedBy { it.start }
        val fmt = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault())
        val work = list.filter { it.work }.sumOf { it.km }
        val all = list.sumOf { it.km }
        val sb = StringBuilder()
        sb.append("יומן נסיעות – ${monthLabel(key)}\n")
        if (info.name.isNotBlank() || info.plate.isNotBlank()) sb.append("רכב: ${listOf(info.name, info.plate).filter { it.isNotBlank() }.joinToString(" · ")}\n")
        sb.append("סה״כ: ${fmtKm(all)} ק״מ · עבודה: ${fmtKm(work)} ק״מ · פרטי: ${fmtKm(all - work)} ק״מ · ${list.size} נסיעות\n\n")
        list.forEach { t ->
            sb.append("${fmt.format(java.util.Date(t.start))} · ${t.from.ifBlank { "?" }} ← ${t.to.ifBlank { "?" }} · ${fmtKm(t.km)} ק״מ · ${if (t.work) "עבודה" else "פרטי"}")
            if (t.note.isNotBlank()) sb.append(" · ${t.note}")
            sb.append("\n")
        }
        return sb.toString()
    }
}

/** Short address for a point ("הרצל 12, חיפה"), off the main thread. Saved places win. */
fun placeName(ctx: Context, lat: Double, lon: Double, cb: (String) -> Unit) {
    CarStore.placeAt(lat, lon)?.let { cb(it.name); return }
    if (lat == 0.0 && lon == 0.0) { cb(""); return }
    val main = Handler(Looper.getMainLooper())
    Thread {
        val a = runCatching {
            @Suppress("DEPRECATION")
            android.location.Geocoder(ctx, java.util.Locale("he", "IL")).getFromLocation(lat, lon, 1)?.firstOrNull()
        }.getOrNull()
        val s = if (a == null) "" else listOfNotNull(
            listOfNotNull(a.thoroughfare, a.subThoroughfare).joinToString(" ").ifBlank { null },
            a.locality ?: a.subAdminArea,
        ).joinToString(", ")
        main.post { cb(s) }
    }.start()
}
