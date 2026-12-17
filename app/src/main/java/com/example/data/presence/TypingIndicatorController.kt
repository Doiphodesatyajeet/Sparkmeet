package com.example.data.presence

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Manages outgoing typing indicator state for the currently active conversation:
 * - Debounces/avoids redundant `true` writes while typing continuously
 * - Auto-clears typing after `timeoutMs` (default 2.5s) of inactivity
 * - Immediately clears typing when draft becomes blank, message is sent,
 *   conversation switches/closes, or app enters the background
 */
class TypingIndicatorController(
    private val scope: CoroutineScope,
    private val timeoutMs: Long = DEFAULT_INACTIVITY_TIMEOUT_MS,
    private val onTypingUpdate: (conversationId: String, userId: String, isTyping: Boolean) -> Unit
) {
    companion object {
        const val DEFAULT_INACTIVITY_TIMEOUT_MS = 2_500L
    }

    private var activeConversationId: String = ""
    private var activeUserId: String = ""
    private var isMarkedTyping: Boolean = false
    private var inactivityJob: Job? = null

    fun onConversationOpened(conversationId: String, userId: String) {
        if (activeConversationId.isNotBlank() &&
            activeConversationId != conversationId
        ) {
            clearTypingNow()
        } else {
            inactivityJob?.cancel()
            inactivityJob = null
        }
        activeConversationId = conversationId
        activeUserId = userId
        isMarkedTyping = false
    }

    fun onDraftChanged(draft: String) {
        setTypingActive(draft.isNotBlank())
    }

    fun setTypingActive(isTyping: Boolean) {
        val convId = activeConversationId
        val uid = activeUserId
        if (convId.isBlank() || uid.isBlank()) return

        if (!isTyping) {
            clearTypingNow()
            return
        }

        if (!isMarkedTyping) {
            isMarkedTyping = true
            onTypingUpdate(convId, uid, true)
        }

        inactivityJob?.cancel()
        inactivityJob = scope.launch {
            delay(timeoutMs)
            clearTypingNow()
        }
    }

    fun clearTypingNow() {
        inactivityJob?.cancel()
        inactivityJob = null
        val convId = activeConversationId
        val uid = activeUserId
        if (isMarkedTyping && convId.isNotBlank() && uid.isNotBlank()) {
            isMarkedTyping = false
            onTypingUpdate(convId, uid, false)
        } else {
            isMarkedTyping = false
        }
    }

    fun onConversationClosed() {
        clearTypingNow()
        activeConversationId = ""
        activeUserId = ""
    }
}
