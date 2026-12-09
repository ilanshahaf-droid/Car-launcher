package com.ilan.carlauncher

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.json.JSONArray
import org.json.JSONObject

data class Palette(
    val name: String, val label: String,
    val bg: Color, val card: Color, val card2: Color, val rail: Color,
    val text: Color, val dim: Color, val light: Boolean = false,
)

/** One dashboard block. size (portrait) / sizeL (landscape): 0 small, 1 normal, 2 large. col is legacy. */
data class Section(val id: String, val visible: Boolean = true, val size: Int = 1, val col: Int = 0, val sizeL: Int = 1)

/** User-editable look & layout. Backed by Compose state so every change shows immediately. */
object Look {
    val palettes = listOf(
        Palette("dark", "כהה", Color(0xFF0B0F14), Color(0xFF161B22), Color(0xFF1F2630), Color(0xFF05080B), Color(0xFFF1F5F9), Color(0xFF94A3B8)),
        Palette("black", "שחור", Color(0xFF000000), Color(0xFF111111), Color(0xFF1C1C1C), Color(0xFF000000), Color(0xFFFFFFFF), Color(0xFF9CA3AF)),
        Palette("navy", "כחול לילה", Color(0xFF0A1428), Color(0xFF13213D), Color(0xFF1D2F52), Color(0xFF060D1C), Color(0xFFEFF4FF), Color(0xFF93A4C3)),
        Palette("forest", "ירוק כהה", Color(0xFF0A1410), Color(0xFF13221B), Color(0xFF1C3127), Color(0xFF050C09), Color(0xFFEEF7F1), Color(0xFF8FB0A0)),
        Palette("light", "בהיר", Color(0xFFEEF2F6), Color(0xFFFFFFFF), Color(0xFFE3E8EF), Color(0xFFDDE3EA), Color(0xFF0F172A), Color(0xFF64748B), light = true),
    )

    val accents = listOf(
        Color(0xFF8AB4F8), Color(0xFF25D366), Color(0xFF2DD4BF), Color(0xFFA78BFA),
        Color(0xFFF472B6), Color(0xFFFBBF24), Color(0xFFFB923C), Color(0xFFF87171),
    )

    val names = mapOf(
        "clock" to "שעון ותאריך", "nav" to "ניווט", "favorites" to "מועדפים",
        "media" to "מוזיקה", "radio" to "רדיו", "whatsapp" to "וואטסאפ", "gmail" to "מיילים (Gmail)", "messages" to "הודעות SMS", "agenda" to "סדר יום",
        "car" to "הרכב (נסיעות ומועדים)",
        "parking" to "איפה חניתי",
        "leave" to "מתי לצאת",
        "toReturn" to "שיחות להחזיר",
    )

    val defaultSections = listOf(
        Section("clock"), Section("media"), Section("radio"), Section("whatsapp"), Section("gmail"),
        Section("messages"), Section("agenda"), Section("leave"), Section("nav"), Section("favorites"), Section("toReturn"), Section("car"), Section("parking"),
    )

    /** Palette name, or "auto" = light by day, dark by night */
    var choice by mutableStateOf("dark")
    var isDay by mutableStateOf(computeDay())
    val palette: Palette
        get() = if (choice == "auto") palettes.first { it.name == if (isDay) "light" else "dark" }
            else palettes.firstOrNull { it.name == choice } ?: palettes[0]

    /** Approximate sunrise/sunset for Israel (incl. summer time) by day of year. */
    fun computeDay(now: java.util.Calendar = java.util.Calendar.getInstance()): Boolean {
        val doy = now.get(java.util.Calendar.DAY_OF_YEAR)
        val c = Math.cos(2 * Math.PI * (doy - 172) / 365.0)
        val sunrise = 6.1 - 0.5 * c
        val sunset = 18.25 + 1.6 * c
        val h = now.get(java.util.Calendar.HOUR_OF_DAY) + now.get(java.util.Calendar.MINUTE) / 60.0
        return h >= sunrise && h < sunset
    }
    var accent by mutableStateOf(accents[0])
    var sections by mutableStateOf(defaultSections)
    var railLeft by mutableStateOf(true)
    // ---- clock / date style ----
    var timeScale by mutableStateOf(1f)
    var timeBold by mutableStateOf(false)
    var timeColor by mutableStateOf(0)      // 0 = theme text colour
    var dateScale by mutableStateOf(1f)
    var dateBold by mutableStateOf(false)
    var dateColor by mutableStateOf(0)
    var clockFont by mutableStateOf("default")   // default | sans | serif | mono | cursive

    val fonts = linkedMapOf("default" to "רגיל", "sans" to "נקי", "serif" to "קלאסי", "mono" to "דיגיטלי", "cursive" to "כתב יד")
    val clockColors = listOf(0, 0xFFFFFFFF.toInt(), 0xFF8AB4F8.toInt(), 0xFF2DD4BF.toInt(), 0xFF25D366.toInt(),
        0xFFFBBF24.toInt(), 0xFFFB923C.toInt(), 0xFFF472B6.toInt(), 0xFFA78BFA.toInt(), 0xFFF87171.toInt())

    /** Landscape: tiles per row (1–4) */
    var perRow by mutableStateOf(2)
    /** Width share of the second (left) column in landscape, 0.3..0.7 */
    var split by mutableStateOf(0.53f)

    private var loaded = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val sp = ctx.getSharedPreferences("look", Context.MODE_PRIVATE)
        choice = sp.getString("palette", "dark") ?: "dark"
        accent = Color(sp.getInt("accent", accents[0].toArgb()))
        railLeft = sp.getBoolean("railLeft", true)
        perRow = sp.getInt("perRow", 2).coerceIn(1, 4)
        timeScale = sp.getFloat("timeScale", 1f); timeBold = sp.getBoolean("timeBold", false); timeColor = sp.getInt("timeColor", 0)
        dateScale = sp.getFloat("dateScale", 1f); dateBold = sp.getBoolean("dateBold", false); dateColor = sp.getInt("dateColor", 0)
        clockFont = sp.getString("clockFont", "default") ?: "default"
        split = sp.getFloat("split", 0.53f)
        val raw = sp.getString("sections", null)
        if (raw != null) runCatching {
            val arr = JSONArray(raw)
            val list = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Section(o.getString("id"), o.optBoolean("visible", true), o.optInt("size", 1), o.optInt("col", 0),
                    o.optInt("sizeL", o.optInt("size", 1)))
            }.filter { it.id in names }
            // add sections introduced in later versions
            val merged = list.toMutableList()
            defaultSections.filter { d -> list.none { it.id == d.id } }.forEach { d ->
                // put new blocks right after the block that precedes them by default
                val before = defaultSections.getOrNull(defaultSections.indexOf(d) - 1)?.id
                val at = merged.indexOfFirst { it.id == before }
                val sec = if (at >= 0) d.copy(col = merged[at].col) else d
                if (at >= 0) merged.add(at + 1, sec) else merged.add(sec)
            }
            // one ordered list (columns were dropped in v1.4): keep the visual order the user had
            sections = (merged.filter { it.col == 0 } + merged.filter { it.col == 1 }).map { it.copy(col = 0) }
        }
    }

    fun save(ctx: Context) {
        val arr = JSONArray()
        sections.forEach { arr.put(JSONObject().put("id", it.id).put("visible", it.visible).put("size", it.size).put("col", it.col).put("sizeL", it.sizeL)) }
        ctx.getSharedPreferences("look", Context.MODE_PRIVATE).edit()
            .putString("palette", choice)
            .putInt("accent", accent.toArgb())
            .putBoolean("railLeft", railLeft)
            .putInt("perRow", perRow)
            .putFloat("timeScale", timeScale).putBoolean("timeBold", timeBold).putInt("timeColor", timeColor)
            .putFloat("dateScale", dateScale).putBoolean("dateBold", dateBold).putInt("dateColor", dateColor)
            .putString("clockFont", clockFont)
            .putFloat("split", split)
            .putString("sections", arr.toString())
            .apply()
    }

    fun update(ctx: Context, id: String, f: (Section) -> Section) {
        sections = sections.map { if (it.id == id) f(it) else it }
        save(ctx)
    }

    /** Move up/down among the blocks of the same column. */
    fun move(ctx: Context, id: String, delta: Int) {
        val l = sections.toMutableList()
        val i = l.indexOfFirst { it.id == id }
        if (i < 0) return
        val j = i + delta
        if (j < 0 || j >= l.size) return
        val t = l[i]; l[i] = l[j]; l[j] = t
        sections = l
        save(ctx)
    }

    /** Move a block to the other column (it goes to the bottom of that column). */
    fun setCol(ctx: Context, id: String, col: Int) {
        val sec = sections.firstOrNull { it.id == id } ?: return
        if (sec.col == col) return
        sections = sections.filterNot { it.id == id } + sec.copy(col = col)
        save(ctx)
    }

    fun reset(ctx: Context) {
        choice = "dark"; accent = accents[0]; sections = defaultSections; railLeft = true; perRow = 2; split = 0.53f
        timeScale = 1f; timeBold = false; timeColor = 0; dateScale = 1f; dateBold = false; dateColor = 0; clockFont = "default"
        save(ctx)
    }
}
