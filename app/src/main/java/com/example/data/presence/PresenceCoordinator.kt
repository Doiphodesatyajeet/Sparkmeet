package com.example.data.presence

import com.example.data.model.UserPresence
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

fun interface PresenceSubscription {
    fun cancel()
}

interface PresenceBackend {
    fun observeConnectionState(onConnectedChanged: (Boolean) -> Unit): PresenceSubscription
    fun observeRemotePresence(uid: String, onPresenceChanged: (UserPresence) -> Unit): PresenceSubscription
    fun armOnDisconnectOffline(uid: String)
    fun cancelOnDisconnect(uid: String)
    fun writeOnline(uid: String, onComplete: ((Boolean) -> Unit)? = null)
    fun writeOffline(uid: String, onComplete: ((Boolean) -> Unit)? = null)
}

/**
 * Coordinates real-time user presence using RTDB `.info/connected`, server `onDisconnect()`,
 * foreground/background lifecycle transitions, sign-out cleanup, and multi-device safety.
 */
class PresenceCoordinator(
    private val backend: PresenceBackend
) {
    private val lock = Any()

    private var activeUid: String? = null
    private var isForeground: Boolean = false
    private var isConnected: Boolean = false
    private var lastRemoteOnline: Boolean? = null
    private var writeSeq: Long = 0L
    private var pendingOnlineWriteSeq: Long = 0L

    private var connectionSub: PresenceSubscription? = null
    private var selfStatusSub: PresenceSubscription? = null

    fun setAuthenticatedUser(uid: String?) {
        val cleanUid = uid?.takeIf { it.isNotBlank() }
        var prevSelfSub: PresenceSubscription? = null
        var prevConnSub: PresenceSubscription? = null
        var shouldSubscribeConnection = false
        var shouldSubscribeSelfForUid: String? = null
        var onlineSeqToSend: Pair<String, Long>? = null

        synchronized(lock) {
            if (cleanUid == activeUid) return
            prevSelfSub = selfStatusSub
            selfStatusSub = null
            lastRemoteOnline = null
            pendingOnlineWriteSeq = 0L
            activeUid = cleanUid

            if (cleanUid == null) {
                prevConnSub = connectionSub
                connectionSub = null
                isConnected = false
            } else {
                if (connectionSub == null) {
                    shouldSubscribeConnection = true
                }
                if (isForeground) {
                    shouldSubscribeSelfForUid = cleanUid
                    if (isConnected) {
                        val seq = ++writeSeq
                        pendingOnlineWriteSeq = seq
                        onlineSeqToSend = cleanUid to seq
                    }
                }
            }
        }

        prevSelfSub?.cancel()
        prevConnSub?.cancel()

        if (shouldSubscribeConnection) {
            val sub = backend.observeConnectionState { connected ->
                onConnectedChanged(connected)
            }
            val keep = synchronized(lock) {
                if (activeUid != null && connectionSub == null) {
                    connectionSub = sub
                    true
                } else {
                    false
                }
            }
            if (!keep) sub.cancel()
        }

        shouldSubscribeSelfForUid?.let { targetUid ->
            attachSelfPresenceObserver(targetUid)
        }

        onlineSeqToSend?.let { (targetUid, seq) ->
            executeGoOnline(targetUid, seq)
        }
    }

    fun setAppForeground(foreground: Boolean) {
        var prevSelfSub: PresenceSubscription? = null
        var shouldSubscribeConnection = false
        var shouldSubscribeSelfForUid: String? = null
        var onlineSeqToSend: Pair<String, Long>? = null
        var offlineSeqToSend: Pair<String, Long>? = null

        synchronized(lock) {
            if (foreground == isForeground) return
            isForeground = foreground
            val uid = activeUid ?: return

            if (foreground) {
                if (connectionSub == null) {
                    shouldSubscribeConnection = true
                }
                if (selfStatusSub == null) {
                    shouldSubscribeSelfForUid = uid
                }
                if (isConnected) {
                    val seq = ++writeSeq
                    pendingOnlineWriteSeq = seq
                    onlineSeqToSend = uid to seq
                }
            } else {
                prevSelfSub = selfStatusSub
                selfStatusSub = null
                lastRemoteOnline = null
                pendingOnlineWriteSeq = 0L
                val seq = ++writeSeq
                offlineSeqToSend = uid to seq
            }
        }

        prevSelfSub?.cancel()

        if (shouldSubscribeConnection) {
            val sub = backend.observeConnectionState { connected ->
                onConnectedChanged(connected)
            }
            val keep = synchronized(lock) {
                if (activeUid != null && connectionSub == null) {
                    connectionSub = sub
                    true
                } else {
                    false
                }
            }
            if (!keep) sub.cancel()
        }

        shouldSubscribeSelfForUid?.let { targetUid ->
            attachSelfPresenceObserver(targetUid)
        }

        onlineSeqToSend?.let { (targetUid, seq) ->
            executeGoOnline(targetUid, seq)
        }

        offlineSeqToSend?.let { (targetUid, seq) ->
            executeGoOffline(targetUid, seq)
        }
    }

    suspend fun prepareForSignOut(fallbackUid: String? = null, timeoutMs: Long = 1500L) {
        var prevSelfSub: PresenceSubscription? = null
        var prevConnSub: PresenceSubscription? = null
        var uidToMarkOffline: String? = null
        var offlineSeq = 0L

        synchronized(lock) {
            uidToMarkOffline = activeUid ?: fallbackUid?.takeIf { it.isNotBlank() }
            activeUid = null
            isConnected = false
            lastRemoteOnline = null
            pendingOnlineWriteSeq = 0L
            offlineSeq = ++writeSeq
            prevSelfSub = selfStatusSub
            selfStatusSub = null
            prevConnSub = connectionSub
            connectionSub = null
        }

        prevSelfSub?.cancel()
        prevConnSub?.cancel()

        val uid = uidToMarkOffline ?: return
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                backend.writeOffline(uid) { ok ->
                    if (ok) {
                        val shouldCancelDisconnect = synchronized(lock) { writeSeq == offlineSeq }
                        if (shouldCancelDisconnect) {
                            backend.cancelOnDisconnect(uid)
                        }
                    }
                    if (cont.isActive) {
                        cont.resume(Unit)
                    }
                }
            }
        }
    }

    private fun attachSelfPresenceObserver(uid: String) {
        val sub = backend.observeRemotePresence(uid) { presence ->
            onSelfRemotePresenceChanged(uid, presence)
        }
        val keep = synchronized(lock) {
            if (activeUid == uid && isForeground && selfStatusSub == null) {
                selfStatusSub = sub
                true
            } else {
                false
            }
        }
        if (!keep) sub.cancel()
    }

    private fun onConnectedChanged(connected: Boolean) {
        val onlineSeqToSend: Pair<String, Long>? = synchronized(lock) {
            isConnected = connected
            val uid = activeUid
            if (connected && isForeground && uid != null) {
                val seq = ++writeSeq
                pendingOnlineWriteSeq = seq
                uid to seq
            } else {
                null
            }
        }

        onlineSeqToSend?.let { (uid, seq) ->
            executeGoOnline(uid, seq)
        }
    }

    private fun onSelfRemotePresenceChanged(uid: String, remote: UserPresence) {
        val reassertToSend: Pair<String, Long>? = synchronized(lock) {
            if (uid != activeUid || !isForeground) {
                null
            } else {
                lastRemoteOnline = remote.isOnline
                // Multi-device safety: if another device for the same account wrote offline
                // (background, sign-out, or onDisconnect), keep the account online while this
                // device remains foregrounded and connected.
                if (!remote.isOnline && isConnected && pendingOnlineWriteSeq == 0L) {
                    val seq = ++writeSeq
                    pendingOnlineWriteSeq = seq
                    uid to seq
                } else {
                    null
                }
            }
        }

        reassertToSend?.let { (targetUid, seq) ->
            executeGoOnline(targetUid, seq)
        }
    }

    private fun executeGoOnline(uid: String, seq: Long) {
        backend.armOnDisconnectOffline(uid)
        backend.writeOnline(uid) {
            synchronized(lock) {
                if (pendingOnlineWriteSeq == seq) {
                    pendingOnlineWriteSeq = 0L
                }
            }
        }
    }

    private fun executeGoOffline(uid: String, seq: Long) {
        backend.writeOffline(uid) { ok ->
            if (ok) {
                val stillBackground = synchronized(lock) {
                    writeSeq == seq && !isForeground
                }
                if (stillBackground) {
                    backend.cancelOnDisconnect(uid)
                }
            }
        }
    }
}
