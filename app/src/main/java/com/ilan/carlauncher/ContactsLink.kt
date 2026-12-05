package com.ilan.carlauncher

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri

/** Favourites (in the order arranged there) and calls to return, from "אנשי הקשר שלי". */
object ContactsLink {
    private val INFO = Uri.parse("content://com.ilan.contacts.info")
    data class Pend(val number: String, val name: String, val count: Int, val at: Long)

    /** favourites + their lookup keys; null when "אנשי הקשר שלי" is not installed / not updated */
    fun favorites(c: Context): List<Pair<Favorite, String>>? = runCatching {
        val out = ArrayList<Pair<Favorite, String>>()
        c.contentResolver.query(Uri.withAppendedPath(INFO, "favorites"), null, null, null, null)?.use { q ->
            while (q.moveToNext()) {
                val num = q.getString(2) ?: ""
                if (num.isNotBlank()) out += Favorite(q.getString(1) ?: "", num) to (q.getString(0) ?: "")
            }
        } ?: return null
        out
    }.getOrNull()

    fun saveOrder(c: Context, lookups: List<String>) {
        val app = c.applicationContext
        Thread { runCatching { app.contentResolver.update(Uri.withAppendedPath(INFO, "favorites"), ContentValues().apply { put("order", lookups.joinToString("\n")) }, null, null) } }.start()
    }

    fun pending(c: Context): List<Pend>? = runCatching {
        val out = ArrayList<Pend>()
        c.contentResolver.query(Uri.withAppendedPath(INFO, "pending"), null, null, null, null)?.use { q ->
            while (q.moveToNext()) out += Pend(q.getString(0) ?: "", q.getString(1) ?: "", q.getInt(2), q.getLong(3))
        } ?: return null
        out
    }.getOrNull()

    /** opens "אנשי הקשר שלי" on its favourites (to star / unstar people) */
    fun openFavorites(c: Context) {
        runCatching {
            c.startActivity(Intent().setClassName("com.ilan.contacts", "com.ilan.contacts.MainActivity").putExtra("tab", "fav")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}
