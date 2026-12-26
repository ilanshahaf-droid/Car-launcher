package com.ilan.carlauncher

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.io.File

/**
 * Adds every app setting to the backup file (screen layout, look, favourite apps, gates, radio stations and their
 * pictures, leaving home, parking, weather, mileage reminder) next to the trip log.
 * The cloud sign-in ("cloud") is deliberately left out: after restoring, sign in again.
 */
object SettingsBackup {
    private val FILES = listOf("car", "favapps", "gates", "leave", "look", "odo_reminder", "parking", "radio", "weather")

    fun addTo(ctx: Context, root: JSONObject) {
        val prefs = JSONObject()
        FILES.forEach { name ->
            val o = JSONObject()
            ctx.getSharedPreferences(name, Context.MODE_PRIVATE).all.forEach { (k, v) ->
                val t = when (v) {
                    is String -> JSONObject().put("t", "s").put("v", v)
                    is Boolean -> JSONObject().put("t", "b").put("v", v)
                    is Int -> JSONObject().put("t", "i").put("v", v)
                    is Long -> JSONObject().put("t", "l").put("v", v)
                    is Float -> JSONObject().put("t", "f").put("v", v.toDouble())
                    is Set<*> -> JSONObject().put("t", "ss").put("v", org.json.JSONArray(v.map { it.toString() }))
                    else -> null
                }
                if (t != null) o.put(k, t)
            }
            prefs.put(name, o)
        }
        root.put("settings", prefs)
        // pictures chosen for radio stations live in the app's private folder
        val pics = JSONObject()
        ctx.filesDir.listFiles()?.filter { it.name.startsWith("radio_") && it.name.endsWith(".png") && it.length() < 2_000_000 }?.forEach {
            pics.put(it.name, Base64.encodeToString(it.readBytes(), Base64.NO_WRAP))
        }
        root.put("pictures", pics)
    }

    fun has(root: JSONObject) = root.has("settings")

    /** Writes the settings back. The app must restart afterwards so every screen reloads them. */
    fun restore(ctx: Context, root: JSONObject) {
        root.optJSONObject("pictures")?.let { pics ->
            pics.keys().forEach { name ->
                if (!name.matches(Regex("radio_\\d+\\.png"))) return@forEach   // only our own picture names
                File(ctx.filesDir, name).writeBytes(Base64.decode(pics.getString(name), Base64.NO_WRAP))
            }
        }
        val prefs = root.optJSONObject("settings") ?: return
        FILES.forEach { name ->
            val o = prefs.optJSONObject(name) ?: return@forEach
            val e = ctx.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear()
            o.keys().forEach { k ->
                val t = o.getJSONObject(k)
                when (t.optString("t")) {
                    "s" -> e.putString(k, t.getString("v").let { fixPicturePath(ctx, it) })
                    "b" -> e.putBoolean(k, t.getBoolean("v"))
                    "i" -> e.putInt(k, t.getInt("v"))
                    "l" -> e.putLong(k, t.getLong("v"))
                    "f" -> e.putFloat(k, t.getDouble("v").toFloat())
                    "ss" -> e.putStringSet(k, t.getJSONArray("v").let { a -> (0 until a.length()).map { a.getString(it) }.toSet() })
                }
            }
            e.commit()
        }
    }

    // a saved picture path from the old install points to the same file name in this install's folder
    private fun fixPicturePath(ctx: Context, v: String): String =
        Regex("/[^\"\\s]*/(radio_\\d+\\.png)").replace(v) { m -> File(ctx.filesDir, m.groupValues[1]).absolutePath }
}
