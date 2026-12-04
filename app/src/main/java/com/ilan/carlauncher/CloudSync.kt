package com.ilan.carlauncher

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Cloud backup of the trip log + car data in Supabase (table car_log, one row per user),
 * signed in with Google through Supabase (PKCE), like סדר יום.
 */
object CloudSync {
    private const val REDIRECT = "com.ilan.carlauncher://auth"
    fun prefs(c: Context) = c.applicationContext.getSharedPreferences("cloud", Context.MODE_PRIVATE)

    /** Shown in the backup screen */
    var status by mutableStateOf("")
    var busy by mutableStateOf(false)
    var account by mutableStateOf("")

    fun init(c: Context) {
        val p = prefs(c)
        account = p.getString("account", "") ?: ""
        status = p.getString("status", "") ?: ""
    }

    fun url(c: Context) = prefs(c).getString("url", "") ?: ""
    fun key(c: Context) = prefs(c).getString("key", "") ?: ""
    fun signedIn(c: Context) = !prefs(c).getString("refresh", "").isNullOrBlank()

    fun signOut(c: Context) {
        prefs(c).edit().remove("refresh").remove("account").remove("uid").remove("lastSync").apply()
        account = ""; setStatus(c, "")
    }

    private fun setStatus(c: Context, s: String) {
        status = s
        prefs(c).edit().putString("status", s).apply()
    }

    private fun b64url(b: ByteArray) = android.util.Base64.encodeToString(b,
        android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)

    /** Opens Google sign-in in the browser; it comes back to com.ilan.carlauncher://auth?code=... */
    fun startGoogle(c: Context, url: String, key: String) {
        val base = url.trim().trimEnd('/')
        val verifier = b64url(java.security.SecureRandom().let { r -> ByteArray(48).also { r.nextBytes(it) } })
        val challenge = b64url(java.security.MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))
        prefs(c).edit().putString("url", base).putString("key", key.trim()).putString("verifier", verifier).apply()
        val u = "$base/auth/v1/authorize?provider=google&redirect_to=" + java.net.URLEncoder.encode(REDIRECT, "UTF-8") +
            "&code_challenge=$challenge&code_challenge_method=s256"
        runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    /** Exchanges the one-time code for a session. Blocking – call off the main thread. */
    fun finishGoogle(c: Context, code: String): String {
        val p = prefs(c)
        return try {
            val verifier = p.getString("verifier", "") ?: ""
            if (verifier.isBlank()) error("בקשת ההתחברות לא נמצאה, נסה שוב")
            val r = http("POST", url(c) + "/auth/v1/token?grant_type=pkce",
                mapOf("apikey" to key(c), "Content-Type" to "application/json"),
                JSONObject().put("auth_code", code).put("code_verifier", verifier).toString())
            if (r.first !in 200..299) error("ההתחברות נכשלה (${r.first}) ${r.second.take(120)}")
            val j = JSONObject(r.second)
            val user = j.optJSONObject("user")
            p.edit().putString("refresh", j.getString("refresh_token")).remove("verifier")
                .putString("account", user?.optString("email") ?: "").putString("uid", user?.optString("id") ?: "")
                .remove("lastSync").apply()
            account = user?.optString("email") ?: ""
            "ok"
        } catch (e: Exception) { "❌ " + (e.message ?: e.javaClass.simpleName) }
    }

    private val main = Handler(Looper.getMainLooper())
    private var pending: Runnable? = null

    /** Debounced sync a few seconds after a change. */
    fun schedule(c: Context) {
        if (!signedIn(c)) return
        val app = c.applicationContext
        pending?.let { main.removeCallbacks(it) }
        val r = Runnable { syncAsync(app) }
        pending = r
        main.postDelayed(r, 5000)
    }

    fun syncAsync(c: Context, done: ((String) -> Unit)? = null) {
        if (!signedIn(c) || busy) return
        val app = c.applicationContext
        busy = true
        Thread {
            val s = syncNow(app)
            main.post { busy = false; setStatus(app, s); done?.invoke(s) }
        }.start()
    }

    /**
     * Two-way: the newer side wins; if both changed since the last sync, everything is merged.
     * Blocking. Must run off the main thread, but touches CarStore on the main thread.
     */
    @Synchronized
    fun syncNow(c: Context): String {
        val p = prefs(c)
        return try {
            val base = url(c); val key = key(c)
            val lr = http("POST", "$base/auth/v1/token?grant_type=refresh_token",
                mapOf("apikey" to key, "Content-Type" to "application/json"),
                JSONObject().put("refresh_token", p.getString("refresh", "")).toString())
            if (lr.first == 400 || lr.first == 401) { p.edit().remove("refresh").apply(); main.post { account = "" }; error("ההתחברות פגה – התחבר שוב עם Google") }
            if (lr.first !in 200..299) error("שגיאת התחברות ${lr.first}")
            val lj = JSONObject(lr.second)
            lj.optString("refresh_token").takeIf { it.isNotBlank() }?.let { p.edit().putString("refresh", it).apply() }
            val uid = lj.optJSONObject("user")?.optString("id")?.takeIf { it.isNotBlank() } ?: (p.getString("uid", "") ?: "")
            val h = mapOf("apikey" to key, "Authorization" to "Bearer " + lj.getString("access_token"), "Content-Type" to "application/json")

            val gr = http("GET", "$base/rest/v1/car_log?select=data,updated_at", h, null)
            if (gr.first == 404 || (gr.first in 400..499 && gr.second.contains("car_log"))) error("הטבלה car_log חסרה – צריך להריץ את car.sql ב-Supabase")
            if (gr.first !in 200..299) error("קריאה מהענן נכשלה ${gr.first} ${gr.second.take(80)}")
            val arr = JSONArray(gr.second)
            val remote = if (arr.length() > 0) arr.getJSONObject(0) else null
            val remoteAt = remote?.optLong("updated_at") ?: 0L
            val lastSync = p.getLong("lastSync", 0L)

            // decide + apply on the main thread (CarStore is UI state)
            var toPush: String? = null
            var pushAt = 0L
            var result = ""
            val latch = java.util.concurrent.CountDownLatch(1)
            main.post {
                try {
                    val localChanged = CarStore.modified > lastSync
                    val remoteChanged = remote != null && remoteAt > lastSync
                    when {
                        remoteChanged && !localChanged -> {
                            CarStore.applyJson(JSONObject(remote!!.getString("data")))
                            CarStore.modified = remoteAt
                            CarStore.save(c, touch = false)
                            result = "התקבלו נתונים מהענן"
                        }
                        remoteChanged && localChanged -> {
                            CarStore.mergeJson(JSONObject(remote!!.getString("data")))
                            CarStore.save(c, sync = false)
                            result = "מוזג עם הענן"
                        }
                        localChanged || remote == null -> result = "נשמר בענן"
                        else -> result = "מעודכן"
                    }
                    if (result != "מעודכן" && result != "התקבלו נתונים מהענן") {
                        if (CarStore.modified == 0L) CarStore.modified = System.currentTimeMillis()
                        pushAt = CarStore.modified
                        toPush = CarStore.toJson().apply { remove("active") }.toString()
                    }
                } catch (e: Exception) { result = "❌ " + (e.message ?: "נתוני הענן פגומים") }
                latch.countDown()
            }
            latch.await()
            if (result.startsWith("❌")) return result
            toPush?.let { data ->
                val body = JSONArray().put(JSONObject().put("user_id", uid).put("data", data).put("updated_at", pushAt)).toString()
                val pr = http("POST", "$base/rest/v1/car_log?on_conflict=user_id",
                    h + ("Prefer" to "resolution=merge-duplicates,return=minimal"), body)
                if (pr.first !in 200..299) error("שמירה בענן נכשלה ${pr.first} ${pr.second.take(80)}")
                p.edit().putLong("lastSync", pushAt).apply()
            } ?: p.edit().putLong("lastSync", maxOf(remoteAt, lastSync)).apply()
            val t = java.text.SimpleDateFormat("d.M HH:mm", java.util.Locale.getDefault()).format(java.util.Date())
            "✓ $result · $t"
        } catch (e: Exception) { "❌ " + (e.message ?: e.javaClass.simpleName) }
    }

    private fun http(method: String, url: String, headers: Map<String, String>, body: String?): Pair<Int, String> {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15000; conn.readTimeout = 20000
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (body != null) { conn.doOutput = true; conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) } }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to text
        } finally { conn.disconnect() }
    }
}

/** Receives com.ilan.carlauncher://auth?code=... after Google sign-in. */
class AuthCallbackActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        val data = intent?.data
        val code = data?.getQueryParameter("code")
        val err = data?.getQueryParameter("error_description") ?: data?.getQueryParameter("error")
        val main = Handler(Looper.getMainLooper())
        CarStore.load(app)
        if (code != null) {
            CloudSync.busy = true
            Thread {
                val r = CloudSync.finishGoogle(app, code)
                main.post {
                    CloudSync.busy = false
                    if (r == "ok") {
                        Toast.makeText(app, "התחברת עם Google", Toast.LENGTH_SHORT).show()
                        CloudSync.syncAsync(app)
                    } else Toast.makeText(app, r, Toast.LENGTH_LONG).show()
                }
            }.start()
        } else Toast.makeText(app, "❌ " + (err ?: "ההתחברות בוטלה"), Toast.LENGTH_LONG).show()
        startActivity(Launch.mainIntent(this).putExtra("screen", "car").putExtra("tab", "backup"))
        finish()
    }
}
