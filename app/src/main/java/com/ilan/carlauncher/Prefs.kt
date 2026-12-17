package com.ilan.carlauncher

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Favorite(val name: String, val number: String)

/** Simple SharedPreferences wrapper for all launcher settings. */
class Prefs(ctx: Context) {
    private val sp = ctx.applicationContext.getSharedPreferences("car", Context.MODE_PRIVATE)

    var carAddress: String
        get() = sp.getString("carAddress", "") ?: ""
        set(v) = sp.edit().putString("carAddress", v).apply()

    /** All Bluetooth devices that start driving mode (address → name). Migrates the old single carAddress. */
    var cars: Map<String, String>
        get() {
            val raw = sp.getString("cars", null)
            if (raw == null) return if (carAddress.isNotBlank()) mapOf(carAddress to carName) else emptyMap()
            val o = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
            return o.keys().asSequence().associateWith { o.optString(it) }
        }
        set(v) {
            val o = JSONObject(); v.forEach { (k, n) -> o.put(k, n) }
            sp.edit().putString("cars", o.toString()).apply()
        }

    /** Name of the device that triggered the current drive (shown in the header) */
    var carName: String
        get() = sp.getString("carName", "") ?: ""
        set(v) = sp.edit().putString("carName", v).apply()

    /** When the car's Bluetooth connected (0 = not connected) – used to start trip recording when the screen opens */
    var connectedAt: Long
        get() = sp.getLong("connectedAt", 0L)
        set(v) = sp.edit().putLong("connectedAt", v).apply()

    var homeAddress: String
        get() = sp.getString("home", "") ?: ""
        set(v) = sp.edit().putString("home", v).apply()

    var workAddress: String
        get() = sp.getString("work", "") ?: ""
        set(v) = sp.edit().putString("work", v).apply()

    /** "waze" or "maps" */
    var navApp: String
        get() = sp.getString("navApp", "waze") ?: "waze"
        set(v) = sp.edit().putString("navApp", v).apply()

    /** Open the navigation app in split screen next to driving mode */
    var splitNav: Boolean
        get() = sp.getBoolean("splitNav", true)
        set(v) = sp.edit().putBoolean("splitNav", v).apply()

    var autoLaunch: Boolean
        get() = sp.getBoolean("autoLaunch", true)
        set(v) = sp.edit().putBoolean("autoLaunch", v).apply()

    var closeOnDisconnect: Boolean
        get() = sp.getBoolean("closeOnDisconnect", true)
        set(v) = sp.edit().putBoolean("closeOnDisconnect", v).apply()

    /** "מתי לצאת": estimate with Google's predicted traffic (needs [googleKey]) and/or show a "plan in Waze" button. */
    /** "מתי לצאת": calendar events with an address become planned trips; [leaveCalIds] empty = all calendars */
    var leaveCal: Boolean
        get() = sp.getBoolean("leaveCal", true)
        set(v) = sp.edit().putBoolean("leaveCal", v).apply()
    var leaveCalIds: Set<String>
        get() = sp.getStringSet("leaveCalIds", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("leaveCalIds", v).apply()

    var leaveGoogle: Boolean
        get() = sp.getBoolean("leaveGoogle", true)
        set(v) = sp.edit().putBoolean("leaveGoogle", v).apply()
    var leaveWaze: Boolean
        get() = sp.getBoolean("leaveWaze", true)
        set(v) = sp.edit().putBoolean("leaveWaze", v).apply()
    var googleKey: String
        get() = sp.getString("googleKey", "") ?: ""
        set(v) = sp.edit().putString("googleKey", v.trim()).apply()

    var readAloud: Boolean
        get() = sp.getBoolean("readAloud", false)
        set(v) = sp.edit().putBoolean("readAloud", v).apply()

    var keepScreenOn: Boolean
        get() = sp.getBoolean("keepScreenOn", true)
        set(v) = sp.edit().putBoolean("keepScreenOn", v).apply()

    /** "spotify" | "pocketcasts" — app for the music card */
    var musicCard: String
        get() = sp.getString("musicCard", "spotify") ?: "spotify"
        set(v) = sp.edit().putString("musicCard", v).apply()

    /** "spotify" | "pocketcasts" — app for the bottom music button */
    var musicButton: String
        get() = sp.getString("musicButton", "spotify") ?: "spotify"
        set(v) = sp.edit().putString("musicButton", v).apply()

    /** favourites come from "אנשי הקשר שלי" (starred contacts, same order) */
    var favFromContacts: Boolean
        get() = sp.getBoolean("favFromContacts", true)
        set(v) = sp.edit().putBoolean("favFromContacts", v).apply()

    /** "separate" = radio has its own block; "combined" = the music block switches Spotify / Pocket Casts / radio */
    var radioMode: String
        get() = sp.getString("radioMode", "separate") ?: "separate"
        set(v) = sp.edit().putString("radioMode", v).apply()

    /** in combined mode: what the music block shows now */
    var musicSource: String
        get() = sp.getString("musicSource", "spotify") ?: "spotify"
        set(v) = sp.edit().putString("musicSource", v).apply()

    var favorites: List<Favorite>
        get() {
            val arr = runCatching { JSONArray(sp.getString("favorites", "[]")) }.getOrElse { JSONArray() }
            return (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Favorite(o.optString("name"), o.optString("number"))
            }
        }
        set(v) {
            val arr = JSONArray()
            v.forEach { arr.put(JSONObject().put("name", it.name).put("number", it.number)) }
            sp.edit().putString("favorites", arr.toString()).apply()
        }
}
