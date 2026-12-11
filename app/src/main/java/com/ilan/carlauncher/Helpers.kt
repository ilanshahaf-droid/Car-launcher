package com.ilan.carlauncher

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.Settings
import android.speech.tts.TextToSpeech
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.Calendar
import java.util.Locale

const val ACTION_CLOSE = "com.ilan.carlauncher.CLOSE"

val MUSIC_APPS = linkedMapOf("spotify" to ("Spotify" to "com.spotify.music"),
    "pocketcasts" to ("Pocket Casts" to "au.com.shiftyjelly.pocketcasts"))
fun musicPkg(key: String) = MUSIC_APPS[key]?.second ?: "com.spotify.music"
fun musicLabel(key: String) = MUSIC_APPS[key]?.first ?: "Spotify"

/** Contact thumbnail by phone number (needs READ_CONTACTS), cached. */
private val photoCache = mutableMapOf<String, android.graphics.Bitmap?>()
fun contactPhoto(ctx: Context, number: String): android.graphics.Bitmap? {
    if (number.isBlank() || !ctx.hasPerm(Manifest.permission.READ_CONTACTS)) return null
    if (photoCache.containsKey(number)) return photoCache[number]
    val bmp = runCatching {
        val uri = Uri.withAppendedPath(android.provider.ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        val id = ctx.contentResolver.query(uri, arrayOf(android.provider.ContactsContract.PhoneLookup._ID), null, null, null)
            ?.use { c -> if (c.moveToFirst()) c.getLong(0) else null } ?: return@runCatching null
        val contactUri = android.content.ContentUris.withAppendedId(android.provider.ContactsContract.Contacts.CONTENT_URI, id)
        android.provider.ContactsContract.Contacts.openContactPhotoInputStream(ctx.contentResolver, contactUri, false)
            ?.use { android.graphics.BitmapFactory.decodeStream(it) }
            ?: android.provider.ContactsContract.Contacts.openContactPhotoInputStream(ctx.contentResolver, contactUri, true)
                ?.use { android.graphics.BitmapFactory.decodeStream(it) }
    }.getOrNull()
    photoCache[number] = bmp
    return bmp
}
fun clearPhotoCache() = photoCache.clear()

fun Context.hasPerm(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

/** Starts / closes the launcher when the chosen car Bluetooth device connects / disconnects. */
class CarBtReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val prefs = Prefs(ctx)
        val cars = prefs.cars
        if (cars.isEmpty()) return
        @Suppress("DEPRECATION")
        val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        val addr = dev?.address ?: return
        if (addr !in cars) return
        if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED) prefs.carName = cars[addr] ?: ""
        CarStore.load(ctx)
        when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> {
                prefs.connectedAt = System.currentTimeMillis()
                // may be refused from the background on newer Android; MainActivity starts it again when it opens
                if (CarStore.autoTrack) TripService.start(ctx)
                if (prefs.autoLaunch) Launch.start(ctx)
            }
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                val drivingSince = prefs.connectedAt
                prefs.connectedAt = 0L
                Parking.saveOnDisconnect(ctx)   // before the trip is closed: its last GPS point is the parking spot
                TripService.stop(ctx)
                OdoReminder.maybe(ctx, drivingSince)   // weekly "update the odometer" right after parking, still in the car
                Launch.cancelNotice(ctx)
                GateWatchService.stop(ctx)
                if (prefs.closeOnDisconnect) ctx.sendBroadcast(Intent(ACTION_CLOSE).setPackage(ctx.packageName))
            }
        }
    }
}

object Launch {
    private const val CH = "drive"
    private const val ID = 7

    fun mainIntent(ctx: Context) = Intent(ctx, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    /** Background start: direct if "display over other apps" is allowed, otherwise a full-screen notification. */
    fun start(ctx: Context) {
        if (Settings.canDrawOverlays(ctx)) {
            runCatching { ctx.startActivity(mainIntent(ctx)); return }
        }
        notice(ctx)
    }

    private fun notice(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CH, "התחלת נסיעה", NotificationManager.IMPORTANCE_HIGH))
        }
        val pi = PendingIntent.getActivity(ctx, 0, mainIntent(ctx),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("מחובר לרכב 🚗")
            .setContentText("הקש כדי לפתוח את מצב נהיגה")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setContentIntent(pi)
            .setFullScreenIntent(pi, true)
            .setAutoCancel(true)
            .build()
        if (Build.VERSION.SDK_INT < 33 || ctx.hasPerm(Manifest.permission.POST_NOTIFICATIONS)) nm.notify(ID, n)
    }

    fun cancelNotice(ctx: Context) = ctx.getSystemService(NotificationManager::class.java).cancel(ID)
}

/** Hebrew text-to-speech, lazily initialised. */
object Speaker {
    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = mutableListOf<String>()
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** true while something is being read aloud (the screen shows "tap to stop") */
    var speaking by androidx.compose.runtime.mutableStateOf(false)

    /** A phone call (ringing, in a call or a VoIP call) is going on. */
    fun inCall(ctx: Context): Boolean {
        val am = ctx.getSystemService(android.media.AudioManager::class.java) ?: return false
        return am.mode == android.media.AudioManager.MODE_IN_CALL || am.mode == android.media.AudioManager.MODE_IN_COMMUNICATION ||
            am.mode == android.media.AudioManager.MODE_RINGTONE || am.mode == android.media.AudioManager.MODE_CALL_SCREENING ||
            callNotificationShown()
    }

    /** A regular or WhatsApp (or any VoIP) call shows a "call" notification while ringing / talking. */
    private fun callNotificationShown(): Boolean = try {
        NotifListener.instance?.activeNotifications?.any {
            it.notification.category == android.app.Notification.CATEGORY_CALL ||
                (it.packageName in setOf("com.samsung.android.incallui", "com.android.incallui", "com.google.android.dialer", "com.android.server.telecom"))
        } == true
    } catch (_: Exception) { false }

    /** Music, a podcast or the radio is playing. */
    fun musicOn(ctx: Context): Boolean =
        musicPlaying() || Radio.playing || (ctx.getSystemService(android.media.AudioManager::class.java)?.isMusicActive == true && !speaking)

    /**
     * Automatic announcements (messages, mail, weather, gates): never during a call (regular or WhatsApp)
     * and never while music / podcast / radio plays.
     */
    fun sayAuto(ctx: Context, text: String) {
        if (inCall(ctx) || musicOn(ctx)) return
        say(ctx, text)
    }

    /** Reads now – used when you press 🔊 yourself. */
    fun say(ctx: Context, text: String) {
        if (tts == null) {
            tts = TextToSpeech(ctx.applicationContext) { status ->
                ready = status == TextToSpeech.SUCCESS
                if (ready) {
                    tts?.language = Locale("he", "IL")
                    tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
                        override fun onStart(id: String?) { main.post { speaking = true } }
                        override fun onDone(id: String?) { main.post { speaking = tts?.isSpeaking == true } }
                        @Deprecated("Deprecated in Java") override fun onError(id: String?) { main.post { speaking = tts?.isSpeaking == true } }
                        override fun onStop(id: String?, interrupted: Boolean) { main.post { speaking = false } }
                    })
                    pending.forEach { speakNow(it) }
                }
                pending.clear()
            }
        }
        if (ready) speakNow(text) else pending += text
    }

    private fun speakNow(t: String) {
        speaking = true
        tts?.speak(t, TextToSpeech.QUEUE_ADD, null, t.hashCode().toString() + System.nanoTime())
    }

    fun stop() { tts?.stop(); pending.clear(); speaking = false }
}

data class AgendaItem(val title: String, val begin: Long, val end: Long, val allDay: Boolean, val location: String)

/** Remaining calendar events for today (and early tomorrow), from the device calendar. */
fun loadAgenda(ctx: Context): List<AgendaItem> {
    if (!ctx.hasPerm(Manifest.permission.READ_CALENDAR)) return emptyList()
    val now = System.currentTimeMillis()
    val end = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, 1); set(Calendar.HOUR_OF_DAY, 12); set(Calendar.MINUTE, 0)
    }.timeInMillis
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
        android.content.ContentUris.appendId(it, now - 6 * 3600_000L)
        android.content.ContentUris.appendId(it, end)
    }.build()
    val out = mutableListOf<AgendaItem>()
    runCatching {
        ctx.contentResolver.query(uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext()) {
                val item = AgendaItem(c.getString(0) ?: "", c.getLong(1), c.getLong(2), c.getInt(3) == 1, c.getString(4) ?: "")
                if (item.end > now && !item.allDay) out += item
            }
        }
    }
    return out.take(6)
}

// ---------- launching other apps ----------

fun Context.openApp(pkg: String): Boolean {
    val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
    startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return true
}

fun Context.installed(pkg: String) = packageManager.getLaunchIntentForPackage(pkg) != null

fun Context.navigateTo(address: String, app: String) {
    val q = Uri.encode(address)
    val i = if (app == "waze" && installed("com.waze"))
        Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?q=$q&navigate=yes")).setPackage("com.waze")
    else Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$q")).setPackage("com.google.android.apps.maps")
    runCatching { startActivity(i.addFlags(navFlags())) }
        .onFailure { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).addFlags(navFlags())) } }
}

/** NEW_TASK, plus LAUNCH_ADJACENT (split screen) when enabled. Android 12L+ can enter split screen from full screen. */
fun Context.navFlags(): Int {
    var f = Intent.FLAG_ACTIVITY_NEW_TASK
    if (Prefs(this).splitNav && Build.VERSION.SDK_INT >= 24) f = f or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
    return f
}

private fun Context.openNavApp(pkg: String): Boolean {
    val i = packageManager.getLaunchIntentForPackage(pkg) ?: return false
    return runCatching { startActivity(i.addFlags(navFlags())) }.isSuccess
}

fun Context.openNav(app: String) {
    if (app == "waze" && openNavApp("com.waze")) return
    if (openNavApp("com.google.android.apps.maps")) return
    openNavApp("com.waze")
}

fun Context.call(number: String) {
    val uri = Uri.parse("tel:" + Uri.encode(number))
    val i = if (hasPerm(Manifest.permission.CALL_PHONE)) Intent(Intent.ACTION_CALL, uri) else Intent(Intent.ACTION_DIAL, uri)
    runCatching { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

fun Context.openDialer() {
    runCatching { startActivity(Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** PalGate (com.bluegate.app) — its main screen lists all your gates. Falls back to the Play Store if missing. */
fun Context.openPalGate() {
    if (openApp("com.bluegate.app")) return
    runCatching {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.bluegate.app")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=com.bluegate.app")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

fun Context.openBluetoothSettings() {
    // Ilan's own Bluetooth app ("הבלוטות' שלי"); the phone's Bluetooth settings if it isn't installed
    if (openApp("com.ilan.btmanager")) return
    runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { runCatching { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

/** Stops everything that belongs to a drive (gate tracking, notifications) and asks the screen to close. */
fun exitDrivingMode(ctx: Context) {
    GateWatchService.stop(ctx)
    Radio.stop(ctx)
    TripService.stop(ctx)
    Prefs(ctx).connectedAt = 0L
    Launch.cancelNotice(ctx)
    // clear our notifications, but keep "איפה חניתי"
    runCatching {
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        nm.activeNotifications.filter { it.id != Parking.NOTE_ID }.forEach { nm.cancel(it.tag, it.id) }
    }
    ctx.sendBroadcast(Intent(ACTION_CLOSE).setPackage(ctx.packageName))
}

/** "כיבוי מצב נהיגה" button in the notification shade. */
class ExitReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) = exitDrivingMode(ctx)
}

/** All events of a whole day (0 = today, 1 = tomorrow), including past and all-day ones, for the full agenda view. */
fun loadDay(ctx: Context, dayOffset: Int): List<AgendaItem> {
    if (!ctx.hasPerm(Manifest.permission.READ_CALENDAR)) return emptyList()
    val day = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, dayOffset)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val start = day.timeInMillis
    val end = start + 24 * 3600_000L
    val y = day.get(Calendar.YEAR); val d = day.get(Calendar.DAY_OF_YEAR)
    val utc = Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC"))
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
        android.content.ContentUris.appendId(it, start - 24 * 3600_000L)
        android.content.ContentUris.appendId(it, end + 24 * 3600_000L)
    }.build()
    val out = mutableListOf<AgendaItem>()
    runCatching {
        ctx.contentResolver.query(uri,
            arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION),
            null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { c ->
            while (c.moveToNext()) {
                val item = AgendaItem(c.getString(0) ?: "", c.getLong(1), c.getLong(2), c.getInt(3) == 1, c.getString(4) ?: "")
                val keep = if (item.allDay) {
                    // all-day events are stored at UTC midnight: compare dates in UTC
                    utc.timeInMillis = item.begin
                    val firstDay = utc.get(Calendar.YEAR) * 400 + utc.get(Calendar.DAY_OF_YEAR)
                    utc.timeInMillis = item.end - 1
                    val lastDay = utc.get(Calendar.YEAR) * 400 + utc.get(Calendar.DAY_OF_YEAR)
                    (y * 400 + d) in firstDay..lastDay
                } else item.begin < end && item.end > start
                if (keep) out += item
            }
        }
    }
    return out.sortedWith(compareBy({ !it.allDay }, { it.begin }))
}

/** Navigate to exact coordinates (a saved place) with Waze or Google Maps. */
fun Context.navigateToPoint(lat: Double, lon: Double, app: String) {
    val i = if (app == "waze" && installed("com.waze"))
        Intent(Intent.ACTION_VIEW, Uri.parse("https://waze.com/ul?ll=$lat,$lon&navigate=yes")).setPackage("com.waze")
    else Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$lat,$lon")).setPackage("com.google.android.apps.maps")
    runCatching { startActivity(i.addFlags(navFlags())) }
        .onFailure { runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:$lat,$lon?q=$lat,$lon")).addFlags(navFlags())) } }
}

/**
 * Is one of the chosen car devices really connected right now?
 * Asks Android directly (BluetoothDevice.isConnected); if that is not available, falls back to the
 * last connect/disconnect broadcast. A stale "connected" mark (missed disconnect) is cleared.
 */
@android.annotation.SuppressLint("MissingPermission")
fun carConnected(ctx: Context): String? {
    val prefs = Prefs(ctx)
    val cars = prefs.cars
    if (cars.isEmpty()) return null
    val canAsk = Build.VERSION.SDK_INT < 31 || ctx.hasPerm(Manifest.permission.BLUETOOTH_CONNECT)
    if (canAsk) {
        val answer = runCatching {
            val adapter = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter
            if (adapter == null || !adapter.isEnabled) return@runCatching emptyList<String>()
            val m = BluetoothDevice::class.java.getMethod("isConnected")
            adapter.bondedDevices.filter { it.address in cars && (m.invoke(it) as? Boolean == true) }.map { it.address }
        }.getOrNull()
        if (answer != null) {
            if (answer.isEmpty()) {
                if (prefs.connectedAt != 0L) prefs.connectedAt = 0L
                return null
            }
            return cars[answer.first()]?.ifBlank { null } ?: "רכב"
        }
    }
    val conn = prefs.connectedAt
    return if (conn > 0 && System.currentTimeMillis() - conn < 12 * 3600_000L) prefs.carName.ifBlank { "רכב" } else null
}
