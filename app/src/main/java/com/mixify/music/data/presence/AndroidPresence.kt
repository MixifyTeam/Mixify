package com.mixify.music.data.presence

import android.content.Context
import java.util.UUID

/** Android identity for the foreground Listen Together screen. */
object AndroidPresence {
    private const val PREFS = "presence"
    private const val KEY_INSTALL_ID = "install_id"

    fun create(context: Context): Presence = Presence(PresencePlatform.Android, installId(context))

    /** Random and local to this install: not the device, and not the account. */
    private fun installId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_INSTALL_ID, null)?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_INSTALL_ID, id).apply()
        return id
    }
}
