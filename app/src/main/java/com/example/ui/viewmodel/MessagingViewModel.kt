package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.ChatMessage
import com.example.data.model.ConversationSummary
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.data.model.canonicalPairId
import com.example.data.presence.TypingIndicatorController
import com.example.data.repository.ChatRepository
import com.example.data.repository.ConnectionRepository
import com.example.data.repository.UserRepository
import com.example.service.SparkActiveSessionManager
import com.example.util.SparkSoundManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MessagingViewModel(application: Application) : AndroidViewModel(application) {

    private val chatRepository = ChatRepository(application)
    private val userRepository = UserRepository(application)
    private val connectionRepository = ConnectionRepository()

    private val typingController = TypingIndicatorController(viewModelScope) { convId, myUid, isTyping ->
        chatRepository.setTyping(convId, myUid, isTyping)
    }

    private var boundUid: String = ""
    private var observedConnectionsUid: String = ""
    private var connectionsJob: Job? = null
    private var conversationsJob: Job? = null
    private var activeMessagesJob: Job? = null
    private var typingJob: Job? = null
    private var partnerPresenceJob: Job? = null

    private val _rawConversations = MutableStateFlow<List<ConversationSummary>>(emptyList())
    private val _connectedFriendIds = MutableStateFlow<Set<String>>(emptySet())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val conversationPartnersPresence: Flow<Map<String, UserPresence>> = combine(
        _rawConversations,
        _connectedFriendIds
    ) { list, connectedIds ->
        list.asSequence()
            .map { it.partnerUser.userId }
            .filter { it.isNotBlank() && it in connectedIds }
            .distinct()
            .sorted()
            .toList()
    }
        .distinctUntilChanged()
        .flatMapLatest { partnerIds ->
            if (partnerIds.isEmpty()) flowOf(emptyMap()) else userRepository.observeUsersPresence(partnerIds)
        }

    val conversations: StateFlow<List<ConversationSummary>> = combine(
        _rawConversations,
        conversationPartnersPresence,
        _connectedFriendIds
    ) { summaries, presenceMap, connectedIds ->
        summaries.map { summary ->
            val partnerId = summary.partnerUser.userId
            val live = if (partnerId in connectedIds) presenceMap[partnerId] else null
            val online = live?.isOnline == true
            if (online != summary.partnerUser.isOnline) {
                summary.copy(partnerUser = summary.partnerUser.copy(isOnline = online))
            } else {
                summary
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _unreadTotal = MutableStateFlow(0)
    val unreadTotal: StateFlow<Int> = _unreadTotal.asStateFlow()

    private val _activePartner = MutableStateFlow<UserProfile?>(null)
    val activePartner: StateFlow<UserProfile?> = _activePartner.asStateFlow()

    private val _activePartnerPresence = MutableStateFlow(UserPresence())
    val activePartnerPresence: StateFlow<UserPresence> = _activePartnerPresence.asStateFlow()

    private val _activeConversationId = MutableStateFlow("")
    val activeConversationId: StateFlow<String> = _activeConversationId.asStateFlow()

    private val _activeMessages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val activeMessages: StateFlow<List<ChatMessage>> = _activeMessages.asStateFlow()

    private val _isPartnerTyping = MutableStateFlow(false)
    val isPartnerTyping: StateFlow<Boolean> = _isPartnerTyping.asStateFlow()

    private val _isSendingMedia = MutableStateFlow(false)
    val isSendingMedia: StateFlow<Boolean> = _isSendingMedia.asStateFlow()

    fun bindUser(uid: String) {
        if (uid.isBlank() || uid == boundUid) {
            if (uid.isBlank()) {
                val previousUid = boundUid
                boundUid = ""
                observedConnectionsUid = ""
                connectionsJob?.cancel()
                connectionsJob = null
                conversationsJob?.cancel()
                if (previousUid.isNotBlank()) {
                    closeChat(previousUid)
                } else {
                    typingController.onConversationClosed()
                }
                _rawConversations.value = emptyList()
                _connectedFriendIds.value = emptySet()
                _unreadTotal.value = 0
            }
            return
        }
        boundUid = uid
        ensureConnectionsObserved(uid)
        conversationsJob?.cancel()
        conversationsJob = viewModelScope.launch {
            combine(
                chatRepository.observeConversations(uid),
                connectionRepository.observeBlockedUserIds(uid)
            ) { rawList, blockedIds ->
                rawList to blockedIds
            }.collect { (rawList, blockedIds) ->
                val summaries = chatRepository.buildSummaries(rawList, blockedIds)
                _rawConversations.value = summaries
                _unreadTotal.value = summaries.sumOf { it.unreadCount }
            }
        }
    }

    private fun ensureConnectionsObserved(uid: String) {
        if (uid.isBlank() || observedConnectionsUid == uid) return
        observedConnectionsUid = uid
        connectionsJob?.cancel()
        connectionsJob = viewModelScope.launch {
            combine(
                connectionRepository.observeConnections(uid),
                connectionRepository.observeBlockedUserIds(uid)
            ) { conns, blockedIds ->
                conns.asSequence()
                    .map { it.partnerIdFor(uid) }
                    .filter { it.isNotBlank() && it != uid && it !in blockedIds }
                    .toSet()
            }.collect { friendIds ->
                _connectedFriendIds.value = friendIds
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun openChat(myUid: String, partnerUid: String) {
        if (myUid.isBlank() || partnerUid.isBlank()) return
        ensureConnectionsObserved(myUid)
        val convId = canonicalPairId(myUid, partnerUid)

        typingController.onConversationOpened(convId, myUid)
        _activeConversationId.value = convId
        _isPartnerTyping.value = false
        _activePartnerPresence.value = UserPresence()
        SparkActiveSessionManager.activeChatUserId = partnerUid

        viewModelScope.launch {
            val loadedPartner = userRepository.getUserProfile(partnerUid)
                ?: UserProfile(userId = partnerUid, name = "Matang Connect Friend")
            if (_activeConversationId.value == convId) {
                _activePartner.value = loadedPartner
            }
            chatRepository.ensureConversationExists(myUid, partnerUid)
            chatRepository.markConversationRead(convId, myUid)
        }

        partnerPresenceJob?.cancel()
        partnerPresenceJob = viewModelScope.launch {
            _connectedFriendIds
                .map { partnerUid in it }
                .distinctUntilChanged()
                .flatMapLatest { isFriend ->
                    if (isFriend) userRepository.observeUserPresence(partnerUid)
                    else flowOf(UserPresence())
                }
                .collect { presence ->
                    if (_activeConversationId.value == convId &&
                        SparkActiveSessionManager.activeChatUserId == partnerUid
                    ) {
                        _activePartnerPresence.value = presence
                    }
                }
        }

        activeMessagesJob?.cancel()
        activeMessagesJob = viewModelScope.launch {
            chatRepository.observeMessages(convId).collect { list ->
                if (_activeConversationId.value == convId) {
                    _activeMessages.value = list.filter { myUid !in it.deletedForUsers }
                    if (list.any { it.receiverId == myUid && !it.isRead }) {
                        chatRepository.markConversationRead(convId, myUid)
                    }
                }
            }
        }

        typingJob?.cancel()
        typingJob = viewModelScope.launch {
            _connectedFriendIds
                .map { partnerUid in it }
                .distinctUntilChanged()
                .flatMapLatest { isFriend ->
                    if (isFriend) chatRepository.observePartnerTyping(convId, partnerUid)
                    else flowOf(false)
                }
                .collect { typing ->
                    if (_activeConversationId.value == convId) {
                        _isPartnerTyping.value = typing
                    }
                }
        }
    }

    fun closeChat(myUid: String = "") {
        val effectiveUid = myUid.ifBlank { boundUid }
        val convId = _activeConversationId.value
        typingController.onConversationClosed()
        if (convId.isBlank() && effectiveUid.isBlank()) {
            SparkActiveSessionManager.activeChatUserId = null
            return
        }
        SparkActiveSessionManager.activeChatUserId = null
        activeMessagesJob?.cancel()
        typingJob?.cancel()
        partnerPresenceJob?.cancel()
        _activeConversationId.value = ""
        _activePartner.value = null
        _activePartnerPresence.value = UserPresence()
        _activeMessages.value = emptyList()
        _isPartnerTyping.value = false
    }

    fun sendText(sender: UserProfile, partnerUid: String, text: String, onError: (String) -> Unit) {
        typingController.clearTypingNow()
        viewModelScope.launch {
            val res = chatRepository.sendTextMessage(sender, partnerUid, text)
            if (res.isSuccess) {
                SparkSoundManager.playMessageSendSound(getApplication())
            } else {
                onError(res.exceptionOrNull()?.message ?: "Failed to send message")
            }
        }
    }

    fun sendImage(sender: UserProfile, partnerUid: String, imageUri: Uri, onError: (String) -> Unit) {
        typingController.clearTypingNow()
        viewModelScope.launch {
            _isSendingMedia.value = true
            val res = chatRepository.sendImageMessage(sender, partnerUid, imageUri)
            _isSendingMedia.value = false
            if (res.isSuccess) {
                SparkSoundManager.playMessageSendSound(getApplication())
            } else {
                onError(res.exceptionOrNull()?.message ?: "Failed to send photo")
            }
        }
    }

    fun onDraftTextChanged(myUid: String, draft: String) {
        val convId = _activeConversationId.value
        if (convId.isBlank() || myUid.isBlank()) return
        typingController.onDraftChanged(draft)
    }

    fun setTyping(myUid: String, isTyping: Boolean) {
        val convId = _activeConversationId.value
        if (convId.isBlank() || myUid.isBlank()) return
        typingController.setTypingActive(isTyping)
    }

    fun onAppForegrounded() {
        val convId = _activeConversationId.value
        val myUid = boundUid
        if (convId.isNotBlank() && myUid.isNotBlank() &&
            _activeMessages.value.any { it.receiverId == myUid && !it.isRead }
        ) {
            viewModelScope.launch {
                chatRepository.markConversationRead(convId, myUid)
            }
        }
    }

    fun onAppBackgrounded() {
        typingController.clearTypingNow()
    }

    override fun onCleared() {
        typingController.onConversationClosed()
        super.onCleared()
    }

    fun unsendMessage(messageId: String) {
        val convId = _activeConversationId.value
        if (convId.isNotBlank()) {
            viewModelScope.launch {
                chatRepository.unsendMessage(convId, messageId)
            }
        }
    }

    fun deleteMessageForMe(messageId: String, myUid: String) {
        val convId = _activeConversationId.value
        if (convId.isNotBlank()) {
            viewModelScope.launch {
                chatRepository.deleteMessageForMe(convId, messageId, myUid)
            }
        }
    }
}
