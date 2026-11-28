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

    var carName: String
        get() = sp.getString("carName", "") ?: ""
        set(v) = sp.edit().putString("carName", v).apply()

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

    var autoLaunch: Boolean
        get() = sp.getBoolean("autoLaunch", true)
        set(v) = sp.edit().putBoolean("autoLaunch", v).apply()

    var closeOnDisconnect: Boolean
        get() = sp.getBoolean("closeOnDisconnect", true)
        set(v) = sp.edit().putBoolean("closeOnDisconnect", v).apply()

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
