package com.mixify.music.data.listentogether

import android.content.Context
import android.content.Intent
import com.mixify.music.MainActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Navigation relay for tapping a Listen Together chat notification.
 *
 * Security & privacy invariant:
 * - Notification [Intent]s carry ONLY [EXTRA_OPEN_PARTY_CHAT] and an optional
 *   [EXTRA_PARTY_CODE]. Plaintext messages, sender names, and cryptographic keys
 *   are NEVER placed into [Intent] or [android.app.PendingIntent] extras.
 */
object PartyChatDeepLink {

    const val EXTRA_OPEN_PARTY_CHAT = "mixify.listenTogether.openPartyChat"
    const val EXTRA_PARTY_CODE = "mixify.listenTogether.partyCode"

    data class Request(val roomCode: String?)

    private val _pending = MutableStateFlow<Request?>(null)
    val pending: StateFlow<Request?> = _pending.asStateFlow()

    /**
     * Builds an activity launch intent containing only routing flags and the
     * active party code (no message content, sender info, or keys).
     */
    fun createChatIntent(context: Context, roomCode: String): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_OPEN_PARTY_CHAT, true)
            putExtra(EXTRA_PARTY_CODE, roomCode)
        }

    fun consume(intent: Intent?): Boolean {
        if (intent == null || !intent.getBooleanExtra(EXTRA_OPEN_PARTY_CHAT, false)) return false
        val code = intent.getStringExtra(EXTRA_PARTY_CODE)
            ?.filter(Char::isLetterOrDigit)
            ?.uppercase()
            ?.takeIf { it.isNotBlank() }
        intent.removeExtra(EXTRA_OPEN_PARTY_CHAT)
        intent.removeExtra(EXTRA_PARTY_CODE)
        _pending.value = Request(roomCode = code)
        return true
    }

    fun handled() {
        _pending.value = null
    }
}
