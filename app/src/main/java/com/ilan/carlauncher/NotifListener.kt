package com.ilan.carlauncher

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class Msg(
    val key: String,
    val pkg: String,
    val appLabel: String,
    val sender: String,
    val text: String,
    val time: Long,
    val open: PendingIntent?,
    val reply: Notification.Action?,
    /** Unread lines in this conversation, oldest first ("שם: טקסט" in groups) */
    val lines: List<String> = emptyList(),
    val isGroup: Boolean = false,
    val chat: String = sender,
) {
    val isWhatsApp get() = pkg.startsWith("com.whatsapp")
    val isMail get() = pkg == "com.google.android.gm"
    /** Text for reading aloud */
    fun spoken(): String {
        val body = (if (lines.isEmpty()) listOf(text) else lines.takeLast(5)).joinToString(". ")
        if (isMail) return "מייל מ$chat. $text. ${lines.firstOrNull() ?: ""}"
        return if (isGroup) "בקבוצה $chat. $body" else "$chat. $body"
    }
}

data class MediaInfo(
    val pkg: String,
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val playing: Boolean,
)

/**
 * Notification listener: collects new chat messages (WhatsApp, SMS apps) and tracks the
 * active media session (Spotify etc.). State is exposed process-wide through StateFlows.
 */
class NotifListener : NotificationListenerService() {

    companion object {
        val MESSAGING_PKGS = mapOf(
            "com.whatsapp" to "WhatsApp",
            "com.whatsapp.w4b" to "WhatsApp Business",
            "com.ilan.messages" to "הודעות",
            "com.google.android.apps.messaging" to "הודעות",
            "com.samsung.android.messaging" to "הודעות",
            "com.google.android.gm" to "Gmail",
        )

        private val _messages = MutableStateFlow<List<Msg>>(emptyList())
        val messages: StateFlow<List<Msg>> = _messages

        private val _media = MutableStateFlow<MediaInfo?>(null)
        val media: StateFlow<MediaInfo?> = _media

        @Volatile var connected = false
        /** Preferred player when nothing is playing (from settings) */
        @Volatile var preferredPkg = "com.spotify.music"
        private var controller: MediaController? = null

        fun isEnabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.contains(ComponentName(ctx, NotifListener::class.java).flattenToString())
        }

        fun play() = controller?.transportControls?.play()

        @Volatile private var instance: NotifListener? = null
        /** Is a call (regular or WhatsApp/VoIP) ringing or going on right now? */
        fun callShown(): Boolean = try {
            instance?.activeNotifications?.any {
                it.notification.category == Notification.CATEGORY_CALL ||
                    it.packageName in setOf("com.samsung.android.incallui", "com.android.incallui", "com.android.server.telecom")
            } == true
        } catch (_: Exception) { false }

        /**
         * Start playback in an app without opening it: through its media session if it has one,
         * otherwise with a "play" media-button press sent to that app (Spotify / Pocket Casts resume their last item).
         */
        fun startPackage(ctx: Context, pkg: String) {
            if (playPackage(pkg)) return
            listOf(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.ACTION_UP).forEach { a ->
                val i = android.content.Intent(android.content.Intent.ACTION_MEDIA_BUTTON).setPackage(pkg)
                    .putExtra(android.content.Intent.EXTRA_KEY_EVENT, android.view.KeyEvent(a, android.view.KeyEvent.KEYCODE_MEDIA_PLAY))
                runCatching { ctx.sendBroadcast(i) }
            }
        }

        /** Resume playback in a given app if it has a media session (e.g. Spotify paused in the background). */
        fun playPackage(pkg: String): Boolean {
            val c = instance?.watched?.firstOrNull { it.packageName == pkg } ?: return false
            return runCatching { c.transportControls.play(); true }.getOrDefault(false)
        }
        fun pause() = controller?.transportControls?.pause()
        fun next() = controller?.transportControls?.skipToNext()
        fun prev() = controller?.transportControls?.skipToPrevious()

        fun dismiss(key: String) {
            _messages.value = _messages.value.filterNot { it.key == key }
        }
    }

    private var sessionManager: MediaSessionManager? = null

    /** Every active session is watched, so whatever starts playing on the phone is shown at once. */
    private var watched: List<MediaController> = emptyList()
    private var lastPlayingPkg: String? = null

    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { list ->
        watchAll(list ?: emptyList())
    }

    private val watchCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = repick()
        override fun onMetadataChanged(metadata: MediaMetadata?) = repick()
        override fun onSessionDestroyed() = refreshSessions()
    }

    private fun refreshSessions() {
        sessionManager?.let { sm -> runCatching { watchAll(sm.getActiveSessions(ComponentName(this, NotifListener::class.java))) } }
    }

    private fun watchAll(list: List<MediaController>) {
        watched.forEach { runCatching { it.unregisterCallback(watchCallback) } }
        watched = list
        list.forEach { runCatching { it.registerCallback(watchCallback) } }
        repick()
    }

    private fun repick() = pickController(watched)

    override fun onListenerConnected() {
        instance = this
        connected = true
        runCatching {
            val sm = getSystemService(MediaSessionManager::class.java)
            sessionManager = sm
            val cn = ComponentName(this, NotifListener::class.java)
            sm.addOnActiveSessionsChangedListener(sessionsListener, cn)
            watchAll(sm.getActiveSessions(cn))
        }
        runCatching { activeNotifications?.forEach { handle(it, announce = false) } }
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        connected = false
        runCatching { sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener) }
        watched.forEach { runCatching { it.unregisterCallback(watchCallback) } }
        watched = emptyList()
        controller = null
    }

    /**
     * Shows what the phone is actually playing. If nothing plays: stay on the current/last-played app
     * (so a paused podcast stays on screen); the settings choice is used only when nothing played yet.
     */
    private fun pickController(list: List<MediaController>) {
        val playing = list.filter { it.playbackState?.state == PlaybackState.STATE_PLAYING }
        val cur = controller
        val best = when {
            playing.isNotEmpty() -> playing.firstOrNull { it.sessionToken == cur?.sessionToken } ?: playing.first()
            else -> list.firstOrNull { it.sessionToken == cur?.sessionToken }
                ?: list.firstOrNull { it.packageName == lastPlayingPkg }
                ?: list.firstOrNull { it.packageName == preferredPkg } ?: list.firstOrNull()
        }
        if (best != null && best.playbackState?.state == PlaybackState.STATE_PLAYING) lastPlayingPkg = best.packageName
        if (best?.sessionToken != cur?.sessionToken) controller = best
        publishMedia()
    }

    private fun publishMedia() {
        val c = controller ?: run { _media.value = null; return }
        val md = c.metadata
        _media.value = MediaInfo(
            pkg = c.packageName,
            title = md?.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "",
            artist = md?.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "",
            art = md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ART),
            playing = c.playbackState?.state == PlaybackState.STATE_PLAYING,
        )
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        // a call starts ringing (regular or WhatsApp) – cut any reading at once
        if (sbn.notification.category == Notification.CATEGORY_CALL) Speaker.stop()
        handle(sbn, announce = true)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName in MESSAGING_PKGS) dismiss(sbn.key)
    }

    /** Gmail: title = sender, text = subject, big text = subject + snippet, sub text = account. */
    private fun handleMail(sbn: StatusBarNotification, announce: Boolean) {
        val n = sbn.notification
        val ex = n.extras
        val sender = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val subject = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val big = ex.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
        val account = ex.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString() ?: ""
        val textLines = ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.map { it.toString() } ?: emptyList()
        var snippet = big.removePrefix(subject).trim()
        if (snippet.isBlank() && textLines.isNotEmpty()) snippet = textLines.take(3).joinToString("\n")
        if (sender.isBlank() && subject.isBlank()) return
        val m = Msg(sbn.key, sbn.packageName, account.ifBlank { "Gmail" }, sender, subject, sbn.postTime,
            n.contentIntent, null, listOf(snippet).filter { it.isNotBlank() }, false, sender)
        val old = _messages.value
        val prev = old.firstOrNull { it.key == m.key }
        if (prev != null && prev.text == m.text && prev.lines == m.lines) return
        _messages.value = (listOf(m) + old.filterNot { it.key == m.key }).sortedByDescending { it.time }.take(40)
        if (announce && prev == null && MainActivity.visible && Prefs(this).readAloud && !musicPlaying()) {
            Speaker.sayAuto(this, "מייל חדש מ$sender. $subject")
        }
    }

    private fun handle(sbn: StatusBarNotification, announce: Boolean) {
        val label = MESSAGING_PKGS[sbn.packageName] ?: return
        val n = sbn.notification
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.category == Notification.CATEGORY_CALL || n.category == Notification.CATEGORY_MISSED_CALL ||
            n.category == Notification.CATEGORY_PROGRESS || n.category == Notification.CATEGORY_SERVICE) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        val ex = n.extras
        if (sbn.packageName == "com.google.android.gm") { handleMail(sbn, announce); return }
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        var text = ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val conv = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
        val isGroup = ex.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) || !conv.isNullOrBlank()
        var chat = conv?.takeIf { it.isNotBlank() } ?: title
        var sender = title
        val lines = mutableListOf<String>()

        @Suppress("DEPRECATION")
        val msgs = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
        if (!msgs.isNullOrEmpty()) {
            msgs.forEach { p ->
                val b = p as? android.os.Bundle ?: return@forEach
                val t = b.getCharSequence("text")?.toString() ?: return@forEach
                val who = b.getCharSequence("sender")?.toString()
                    ?: (if (Build.VERSION.SDK_INT >= 28) (b.get("sender_person") as? android.app.Person)?.name?.toString() else null)
                lines += if (isGroup && !who.isNullOrBlank()) "$who: $t" else t
                if (!who.isNullOrBlank()) sender = who
            }
            lines.lastOrNull()?.let { text = if (isGroup) it.substringAfter(": ", it) else it }
            if (!isGroup) chat = sender.ifBlank { title }
        } else {
            // Older style: text lines
            ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { lines += it.toString() }
        }
        if (chat.isBlank() && text.isBlank()) return
        // WhatsApp's own status notifications ("Checking for new messages", backups, WhatsApp Web)
        if (sbn.packageName.startsWith("com.whatsapp") && msgs.isNullOrEmpty() &&
            (n.category != Notification.CATEGORY_MESSAGE || chat.equals("WhatsApp", true))) return

        val reply = n.actions?.firstOrNull { a -> a.remoteInputs?.any { it.allowFreeFormInput } == true }
        val m = Msg(sbn.key, sbn.packageName, label, if (isGroup) "$sender · $chat" else chat, text, sbn.postTime,
            n.contentIntent, reply, lines.takeLast(10), isGroup, chat)

        val old = _messages.value
        val prev = old.firstOrNull { it.key == m.key }
        if (prev != null && prev.text == m.text && prev.lines.size == m.lines.size) return
        _messages.value = (listOf(m) + old.filterNot { it.key == m.key }).sortedByDescending { it.time }.take(30)

        if (announce && MainActivity.visible && Prefs(this).readAloud && !musicPlaying()) {
            val newLine = if (isGroup) "$sender בקבוצה $chat" else chat
            Speaker.sayAuto(this, "הודעה מ$newLine. $text")
        }
    }
}

/** Don't read messages aloud over music / podcasts */
fun musicPlaying() = NotifListener.media.value?.playing == true

/** Fill the RemoteInput of a notification reply action and send it. */
fun sendReply(ctx: Context, action: Notification.Action, text: String): Boolean = runCatching {
    val intent = android.content.Intent()
    val bundle = android.os.Bundle()
    val inputs = action.remoteInputs ?: return false
    inputs.forEach { bundle.putCharSequence(it.resultKey, text) }
    RemoteInput.addResultsToIntent(inputs, intent, bundle)
    action.actionIntent.send(ctx, 0, intent)
    true
}.getOrDefault(false)
