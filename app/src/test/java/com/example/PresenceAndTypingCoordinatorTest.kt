package com.example

import com.example.data.model.Connection
import com.example.data.model.UserPresence
import com.example.data.presence.PresenceBackend
import com.example.data.presence.PresenceCoordinator
import com.example.data.presence.PresenceSubscription
import com.example.data.presence.TypingIndicatorController
import com.example.data.repository.FriendAccessBackend
import com.example.data.repository.FriendAccessCoordinator
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PresenceAndTypingCoordinatorTest {

    private class FakePresenceBackend : PresenceBackend {
        sealed interface Op {
            data class ArmOnDisconnect(val uid: String) : Op
            data class CancelOnDisconnect(val uid: String) : Op
            data class WriteOnline(val uid: String) : Op
            data class WriteOffline(val uid: String) : Op
        }

        val ops = mutableListOf<Op>()
        var connectedCallback: ((Boolean) -> Unit)? = null
        val remoteCallbacks = mutableMapOf<String, (UserPresence) -> Unit>()

        override fun observeConnectionState(onConnectedChanged: (Boolean) -> Unit): PresenceSubscription {
            connectedCallback = onConnectedChanged
            return PresenceSubscription {
                if (connectedCallback === onConnectedChanged) connectedCallback = null
            }
        }

        override fun observeRemotePresence(uid: String, onPresenceChanged: (UserPresence) -> Unit): PresenceSubscription {
            remoteCallbacks[uid] = onPresenceChanged
            return PresenceSubscription {
                if (remoteCallbacks[uid] === onPresenceChanged) remoteCallbacks.remove(uid)
            }
        }

        override fun armOnDisconnectOffline(uid: String) {
            ops.add(Op.ArmOnDisconnect(uid))
        }

        override fun cancelOnDisconnect(uid: String) {
            ops.add(Op.CancelOnDisconnect(uid))
        }

        override fun writeOnline(uid: String, onComplete: ((Boolean) -> Unit)?) {
            ops.add(Op.WriteOnline(uid))
            onComplete?.invoke(true)
        }

        override fun writeOffline(uid: String, onComplete: ((Boolean) -> Unit)?) {
            ops.add(Op.WriteOffline(uid))
            onComplete?.invoke(true)
        }

        fun emitConnected(connected: Boolean) {
            connectedCallback?.invoke(connected)
        }

        fun emitRemotePresence(uid: String, online: Boolean) {
            remoteCallbacks[uid]?.invoke(UserPresence(isOnline = online, lastSeen = 1000L))
        }
    }

    @Test
    fun presence_foregroundAndConnected_armsOnDisconnectBeforeWritingOnline_andReassertsOnReconnect() {
        val backend = FakePresenceBackend()
        val coordinator = PresenceCoordinator(backend)

        coordinator.setAuthenticatedUser("userA")
        coordinator.setAppForeground(true)
        backend.emitConnected(true)

        val firstArmIndex = backend.ops.indexOfFirst { it == FakePresenceBackend.Op.ArmOnDisconnect("userA") }
        val firstOnlineIndex = backend.ops.indexOfFirst { it == FakePresenceBackend.Op.WriteOnline("userA") }
        assertTrue(firstArmIndex >= 0)
        assertTrue(firstOnlineIndex > firstArmIndex)

        val opsAfterInitialOnline = backend.ops.size
        // Simulated network drop and recovery while app remains open
        backend.emitConnected(false)
        assertEquals(opsAfterInitialOnline, backend.ops.size)

        backend.emitConnected(true)
        val reconnectOps = backend.ops.drop(opsAfterInitialOnline)
        assertEquals(
            listOf(
                FakePresenceBackend.Op.ArmOnDisconnect("userA"),
                FakePresenceBackend.Op.WriteOnline("userA")
            ),
            reconnectOps
        )
    }

    @Test
    fun presence_coldStartBeforeConnected_doesNotIssueDuplicateOnlineWrite() {
        val backend = FakePresenceBackend()
        val coordinator = PresenceCoordinator(backend)

        coordinator.setAppForeground(true)
        coordinator.setAuthenticatedUser("userA")
        assertTrue(backend.ops.isEmpty())

        backend.emitConnected(true)
        assertEquals(
            listOf(
                FakePresenceBackend.Op.ArmOnDisconnect("userA"),
                FakePresenceBackend.Op.WriteOnline("userA")
            ),
            backend.ops
        )
    }

    @Test
    fun presence_backgroundAndSignOut_markOfflineAndCancelOnDisconnect() = runTest {
        val backend = FakePresenceBackend()
        val coordinator = PresenceCoordinator(backend)

        coordinator.setAuthenticatedUser("userA")
        coordinator.setAppForeground(true)
        backend.emitConnected(true)

        val beforeBackground = backend.ops.size
        coordinator.setAppForeground(false)
        val backgroundOps = backend.ops.drop(beforeBackground)
        assertEquals(
            listOf(
                FakePresenceBackend.Op.WriteOffline("userA"),
                FakePresenceBackend.Op.CancelOnDisconnect("userA")
            ),
            backgroundOps
        )

        // Return to foreground, then sign out cleanly
        coordinator.setAppForeground(true)
        val beforeSignOut = backend.ops.size
        coordinator.prepareForSignOut("userA")
        val signOutOps = backend.ops.drop(beforeSignOut)
        assertEquals(
            listOf(
                FakePresenceBackend.Op.WriteOffline("userA"),
                FakePresenceBackend.Op.CancelOnDisconnect("userA")
            ),
            signOutOps
        )
        // Subsequent connected emission after sign-out does nothing
        val afterSignOut = backend.ops.size
        backend.emitConnected(true)
        assertEquals(afterSignOut, backend.ops.size)
    }

    @Test
    fun presence_multiDeviceSameAccount_foregroundDeviceReassertsOnlineWhenOtherDeviceDisconnects() {
        val backend = FakePresenceBackend()
        val device2 = PresenceCoordinator(backend)

        device2.setAuthenticatedUser("alice")
        device2.setAppForeground(true)
        backend.emitConnected(true)

        val countBeforeDisconnectFromDevice1 = backend.ops.count { it == FakePresenceBackend.Op.WriteOnline("alice") }

        // Simulate Device 1 closing/onDisconnect writing online = false to RTDB /status/alice
        backend.emitRemotePresence("alice", online = false)

        val countAfterDisconnectFromDevice1 = backend.ops.count { it == FakePresenceBackend.Op.WriteOnline("alice") }
        assertEquals(countBeforeDisconnectFromDevice1 + 1, countAfterDisconnectFromDevice1)

        // When Device 2 itself goes to background, it stops re-asserting and marks offline
        device2.setAppForeground(false)
        backend.emitRemotePresence("alice", online = false)
        assertEquals(countAfterDisconnectFromDevice1, backend.ops.count { it == FakePresenceBackend.Op.WriteOnline("alice") })
    }

    @Test
    fun typing_autoClearsAfterInactivityTimeout_andDebouncesContinuousEdits() = runTest {
        val updates = mutableListOf<Triple<String, String, Boolean>>()
        val controller = TypingIndicatorController(
            scope = this,
            timeoutMs = 2_500L
        ) { convId, uid, isTyping ->
            updates.add(Triple(convId, uid, isTyping))
        }

        controller.onConversationOpened("alice_bob", "alice")
        controller.onDraftChanged("h")
        controller.onDraftChanged("he")
        controller.onDraftChanged("hel")
        advanceTimeBy(1_500L)
        controller.onDraftChanged("hello")

        // Only one `true` write should have fired across continuous edits
        assertEquals(listOf(Triple("alice_bob", "alice", true)), updates)

        // Still within 2.5s of the last keystroke -> must remain active
        advanceTimeBy(2_400L)
        runCurrent()
        assertEquals(1, updates.size)

        // Passes 2.5s since last keystroke -> auto-clears
        advanceTimeBy(150L)
        runCurrent()
        assertEquals(
            listOf(
                Triple("alice_bob", "alice", true),
                Triple("alice_bob", "alice", false)
            ),
            updates
        )
    }

    @Test
    fun typing_clearsImmediatelyOnBlankSendBackgroundCloseAndConversationSwitch() = runTest {
        val updates = mutableListOf<Triple<String, String, Boolean>>()
        val controller = TypingIndicatorController(
            scope = this,
            timeoutMs = 2_500L
        ) { convId, uid, isTyping ->
            updates.add(Triple(convId, uid, isTyping))
        }

        // 1. Clear on draft becoming empty
        controller.onConversationOpened("alice_bob", "alice")
        controller.onDraftChanged("hi")
        controller.onDraftChanged("")
        assertEquals(false, updates.last().third)

        // 2. Clear on sending / backgrounding
        updates.clear()
        controller.onDraftChanged("ready")
        controller.clearTypingNow()
        assertEquals(
            listOf(
                Triple("alice_bob", "alice", true),
                Triple("alice_bob", "alice", false)
            ),
            updates
        )
        // Advancing past original timeout emits nothing duplicate
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(2, updates.size)

        // 3. Switching conversations clears previous conversation immediately without leaking to new one
        updates.clear()
        controller.onDraftChanged("secret for bob")
        controller.onConversationOpened("alice_charlie", "alice")
        assertEquals(
            listOf(
                Triple("alice_bob", "alice", true),
                Triple("alice_bob", "alice", false)
            ),
            updates
        )

        // 4. Typing in new conversation writes only to new conversation and clears on close
        controller.onDraftChanged("hey charlie")
        controller.onConversationClosed()
        assertTrue(updates.contains(Triple("alice_charlie", "alice", true)))
        assertEquals(Triple("alice_charlie", "alice", false), updates.last())
        assertFalse(updates.drop(2).any { it.first == "alice_bob" })
    }

    private class FakeFriendAccessBackend : FriendAccessBackend {
        val grants = mutableMapOf<String, MutableSet<String>>()
        val updateCalls = mutableListOf<Pair<String, Map<String, Any?>>>()
        var failOwnerRevoke = false

        override suspend fun readGrantedViewerIds(myUid: String): Set<String> =
            grants[myUid]?.toSet() ?: emptySet()

        override suspend fun updateViewerGrants(myUid: String, updates: Map<String, Any?>) {
            updateCalls.add(myUid to updates)
            val set = grants.getOrPut(myUid) { mutableSetOf() }
            updates.forEach { (viewerUid, value) ->
                if (value == true) set.add(viewerUid) else if (value == null) set.remove(viewerUid)
            }
        }

        override suspend fun grantAccess(ownerUid: String, viewerUid: String) {
            grants.getOrPut(ownerUid) { mutableSetOf() }.add(viewerUid)
        }

        override suspend fun revokeAccess(ownerUid: String, viewerUid: String) {
            if (failOwnerRevoke && ownerUid == "alice") {
                throw RuntimeException("simulated failure")
            }
            grants[ownerUid]?.remove(viewerUid)
        }
    }

    @Test
    fun friendAccess_syncsAcceptedAndLegacyMatches_excludesBlocked_andAvoidsRedundantWrites() = runTest {
        val backend = FakeFriendAccessBackend()
        val coordinator = FriendAccessCoordinator(backend)

        // Pre-existing stale grant for removed friend "staleUser" and blocked "blockedLegacy"
        backend.grantAccess("alice", "staleUser")
        backend.grantAccess("alice", "blockedLegacy")

        val activeConn = Connection(
            connectionId = "alice_bob",
            users = listOf("alice", "bob"),
            user1Id = "alice",
            user2Id = "bob",
            source = "friend_request"
        )
        val legacyMatch = Connection(
            connectionId = "alice_charlie",
            users = listOf("alice", "charlie"),
            user1Id = "alice",
            user2Id = "charlie",
            source = "legacy_match"
        )
        val blockedLegacyMatch = Connection(
            connectionId = "alice_blockedLegacy",
            users = listOf("alice", "blockedLegacy"),
            user1Id = "alice",
            user2Id = "blockedLegacy",
            source = "legacy_match"
        )

        coordinator.syncFriendAccess(
            myUid = "alice",
            connections = listOf(activeConn, legacyMatch, blockedLegacyMatch),
            blockedIds = setOf("blockedLegacy")
        )

        assertEquals(setOf("bob", "charlie"), backend.readGrantedViewerIds("alice"))
        assertEquals(1, backend.updateCalls.size)

        // Re-syncing identical state triggers zero extra writes
        coordinator.syncFriendAccess(
            myUid = "alice",
            connections = listOf(activeConn, legacyMatch),
            blockedIds = emptySet()
        )
        assertEquals(1, backend.updateCalls.size)
    }

    @Test
    fun friendAccess_acceptanceGrantsOwnerSide_andRemovalOrBlockRevokesBothDirections() = runTest {
        val backend = FakeFriendAccessBackend()
        val coordinator = FriendAccessCoordinator(backend)

        // Both sides accept / sync -> two-way access established
        coordinator.onFriendshipAccepted(acceptorUid = "bob", partnerUid = "alice")
        coordinator.onFriendshipAccepted(acceptorUid = "alice", partnerUid = "bob")
        assertTrue("alice" in backend.readGrantedViewerIds("bob"))
        assertTrue("bob" in backend.readGrantedViewerIds("alice"))

        // Unfriend or block revokes both directions
        coordinator.onConnectionRemovedOrBlocked(myUid = "alice", partnerUid = "bob")
        assertFalse("bob" in backend.readGrantedViewerIds("alice"))
        assertFalse("alice" in backend.readGrantedViewerIds("bob"))

        // Even if one direction throws, the reverse revocation still executes cleanly
        coordinator.onFriendshipAccepted(acceptorUid = "bob", partnerUid = "alice")
        backend.failOwnerRevoke = true
        coordinator.onConnectionRemovedOrBlocked(myUid = "alice", partnerUid = "bob")
        assertFalse("alice" in backend.readGrantedViewerIds("bob"))
    }
}
