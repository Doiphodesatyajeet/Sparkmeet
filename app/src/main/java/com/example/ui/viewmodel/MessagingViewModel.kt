package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.ChatMessage
import com.example.data.model.ConversationSummary
import com.example.data.model.QuotaExhaustedException
import com.example.data.model.SendMessageSecureResult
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

    companion object {
        fun filterConnectedConversations(
            summaries: List<ConversationSummary>,
            connectedIds: Set<String>,
            presenceMap: Map<String, UserPresence> = emptyMap()
        ): List<ConversationSummary> {
            return summaries
                .filter { it.partnerUser.userId in connectedIds }
                .map { summary ->
                    val partnerId = summary.partnerUser.userId
                    val live = presenceMap[partnerId]
                    val online = live?.isOnline == true
                    if (online != summary.partnerUser.isOnline) {
                        summary.copy(partnerUser = summary.partnerUser.copy(isOnline = online))
                    } else {
                        summary
                    }
                }
        }

        fun computeConnectedUnreadTotal(
            summaries: List<ConversationSummary>,
            connectedIds: Set<String>
        ): Int = summaries
            .filter { it.partnerUser.userId in connectedIds }
            .sumOf { it.unreadCount }

        fun canOpenChatSession(
            myUid: String,
            partnerUid: String,
            connectedIds: Set<String>,
            blockedIds: Set<String>,
            remoteMutualConnection: Boolean
        ): Boolean {
            if (myUid.isBlank() || partnerUid.isBlank() || myUid == partnerUid) return false
            if (partnerUid in blockedIds) return false
            return partnerUid in connectedIds || remoteMutualConnection
        }
    }

    internal var chatRepository = ChatRepository(application)
    private val userRepository = UserRepository(application)
    private val connectionRepository = ConnectionRepository()

    private val typingController = TypingIndicatorController(viewModelScope) { convId, myUid, isTyping ->
        chatRepository.setTyping(convId, myUid, isTyping)
    }

    private var boundUid: String = ""
    private var observedConnectionsUid: String = ""
    private var connectionsJob: Job? = null
    private var conversationsJob: Job? = null
    private var openChatGateJob: Job? = null
    private var activeMessagesJob: Job? = null
    private var typingJob: Job? = null
    private var partnerPresenceJob: Job? = null

    private val _rawConversations = MutableStateFlow<List<ConversationSummary>>(emptyList())
    private val _connectedFriendIds = MutableStateFlow<Set<String>>(emptySet())
    private val _blockedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _hasConnectionsSnapshot = MutableStateFlow(false)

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
        filterConnectedConversations(summaries, connectedIds, presenceMap)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val unreadTotal: StateFlow<Int> = combine(
        _rawConversations,
        _connectedFriendIds
    ) { summaries, connectedIds ->
        computeConnectedUnreadTotal(summaries, connectedIds)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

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

    private val _isSendingText = MutableStateFlow(false)
    val isSendingText: StateFlow<Boolean> = _isSendingText.asStateFlow()

    private val _chatAccessDenied = MutableStateFlow(false)
    val chatAccessDenied: StateFlow<Boolean> = _chatAccessDenied.asStateFlow()

    private data class PendingTextMessageKey(
        val senderUid: String,
        val partnerUid: String,
        val text: String
    )

    private data class PendingImageMessageKey(
        val senderUid: String,
        val partnerUid: String,
        val imageUri: String
    )

    private var pendingTextKey: PendingTextMessageKey? = null
    private var pendingTextClientMessageId: String? = null
    private var pendingImageKey: PendingImageMessageKey? = null
    private var pendingImageClientMessageId: String? = null

    private fun generateClientMessageId(): String =
        "cmsg_${java.util.UUID.randomUUID().toString().replace("-", "")}"

    fun clearChatAccessDenied() {
        _chatAccessDenied.value = false
    }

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
                _blockedIds.value = emptySet()
                _hasConnectionsSnapshot.value = false
                _chatAccessDenied.value = false
                _isSendingText.value = false
                _isSendingMedia.value = false
                pendingTextKey = null
                pendingTextClientMessageId = null
                pendingImageKey = null
                pendingImageClientMessageId = null
            }
            return
        }
        boundUid = uid
        pendingTextKey = null
        pendingTextClientMessageId = null
        pendingImageKey = null
        pendingImageClientMessageId = null
        ensureConnectionsObserved(uid)
        conversationsJob?.cancel()
        conversationsJob = viewModelScope.launch {
            combine(
                chatRepository.observeConversations(uid),
                connectionRepository.observeBlockedUserIds(uid)
            ) { rawList, blockedIds ->
                rawList to blockedIds
            }.collect { (rawList, blockedIds) ->
                _blockedIds.value = blockedIds
                val summaries = chatRepository.buildSummaries(rawList, blockedIds)
                _rawConversations.value = summaries
            }
        }
    }

    private fun ensureConnectionsObserved(uid: String) {
        if (uid.isBlank() || observedConnectionsUid == uid) return
        observedConnectionsUid = uid
        _hasConnectionsSnapshot.value = false
        connectionsJob?.cancel()
        connectionsJob = viewModelScope.launch {
            combine(
                connectionRepository.observeConnections(uid),
                connectionRepository.observeBlockedUserIds(uid)
            ) { conns, blockedIds ->
                val friendIds = conns.asSequence()
                    .map { it.partnerIdFor(uid) }
                    .filter { it.isNotBlank() && it != uid && it !in blockedIds }
                    .toSet()
                friendIds to blockedIds
            }.collect { (friendIds, blockedIds) ->
                _blockedIds.value = blockedIds
                _connectedFriendIds.value = friendIds
                _hasConnectionsSnapshot.value = true
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    fun openChat(myUid: String, partnerUid: String) {
        if (myUid.isBlank() || partnerUid.isBlank()) return
        ensureConnectionsObserved(myUid)
        val convId = canonicalPairId(myUid, partnerUid)

        openChatGateJob?.cancel()
        activeMessagesJob?.cancel()
        typingJob?.cancel()
        partnerPresenceJob?.cancel()

        _chatAccessDenied.value = false
        _activeConversationId.value = convId
        _activePartner.value = null
        _activeMessages.value = emptyList()
        _isPartnerTyping.value = false
        _activePartnerPresence.value = UserPresence()
        SparkActiveSessionManager.activeChatUserId = null

        openChatGateJob = viewModelScope.launch {
            val remoteMutual = if (partnerUid in _connectedFriendIds.value) {
                true
            } else {
                chatRepository.hasMutualConnection(myUid, partnerUid)
            }
            val authorized = canOpenChatSession(
                myUid = myUid,
                partnerUid = partnerUid,
                connectedIds = _connectedFriendIds.value,
                blockedIds = _blockedIds.value,
                remoteMutualConnection = remoteMutual
            )
            if (!authorized || _activeConversationId.value != convId) {
                if (_activeConversationId.value == convId) {
                    _chatAccessDenied.value = true
                    _activeConversationId.value = ""
                    _activeMessages.value = emptyList()
                    SparkActiveSessionManager.activeChatUserId = null
                }
                return@launch
            }

            typingController.onConversationOpened(convId, myUid)
            SparkActiveSessionManager.activeChatUserId = partnerUid

            val loadedPartner = userRepository.getUserProfile(partnerUid)
                ?: UserProfile(userId = partnerUid, name = "SparkMeet Friend")
            if (_activeConversationId.value == convId) {
                _activePartner.value = loadedPartner
            }

            chatRepository.ensureConversationExists(myUid, partnerUid)
            chatRepository.markConversationRead(convId, myUid)

            val connectionActiveFlow = combine(_connectedFriendIds, _hasConnectionsSnapshot) { ids, loaded ->
                !loaded || partnerUid in ids
            }.distinctUntilChanged()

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

            activeMessagesJob = viewModelScope.launch {
                connectionActiveFlow
                    .flatMapLatest { stillConnected ->
                        if (stillConnected) {
                            chatRepository.observeMessages(convId)
                        } else {
                            flowOf<List<ChatMessage>?>(null)
                        }
                    }
                    .collect { list ->
                        if (_activeConversationId.value != convId) return@collect
                        if (list == null) {
                            _activeMessages.value = emptyList()
                            _chatAccessDenied.value = true
                            SparkActiveSessionManager.activeChatUserId = null
                        } else {
                            _activeMessages.value = list.filter { myUid !in it.deletedForUsers }
                            if (list.any { it.receiverId == myUid && !it.isRead }) {
                                chatRepository.markConversationRead(convId, myUid)
                            }
                        }
                    }
            }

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
    }

    fun closeChat(myUid: String = "") {
        val effectiveUid = myUid.ifBlank { boundUid }
        val convId = _activeConversationId.value
        typingController.onConversationClosed()
        openChatGateJob?.cancel()
        if (convId.isBlank() && effectiveUid.isBlank()) {
            SparkActiveSessionManager.activeChatUserId = null
            _chatAccessDenied.value = false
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
        _chatAccessDenied.value = false
    }

    fun sendText(
        sender: UserProfile,
        partnerUid: String,
        text: String,
        onQuotaUpdated: (SendMessageSecureResult) -> Unit = {},
        onQuotaExhausted: (QuotaExhaustedException) -> Unit = {},
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit
    ) {
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return
        if (_isSendingText.value) return
        _isSendingText.value = true
        typingController.clearTypingNow()
        val pendingKey = PendingTextMessageKey(
            senderUid = sender.userId,
            partnerUid = partnerUid,
            text = cleanText
        )
        val clientMessageId = if (pendingTextKey == pendingKey && !pendingTextClientMessageId.isNullOrBlank()) {
            pendingTextClientMessageId!!
        } else {
            generateClientMessageId().also { generated ->
                pendingTextKey = pendingKey
                pendingTextClientMessageId = generated
            }
        }
        viewModelScope.launch {
            try {
                val isConnected = partnerUid !in _blockedIds.value && (
                    partnerUid in _connectedFriendIds.value ||
                        chatRepository.hasMutualConnection(sender.userId, partnerUid)
                    )
                if (!isConnected) {
                    onError("Connect with this member first to start chatting.")
                    return@launch
                }
                val res = chatRepository.sendTextMessage(
                    sender = sender,
                    receiverId = partnerUid,
                    text = cleanText,
                    clientMessageId = clientMessageId,
                    onQuotaResult = onQuotaUpdated
                )
                if (res.isSuccess) {
                    if (pendingTextKey == pendingKey && pendingTextClientMessageId == clientMessageId) {
                        pendingTextKey = null
                        pendingTextClientMessageId = null
                    }
                    SparkSoundManager.playMessageSendSound(getApplication())
                    onSuccess()
                } else {
                    val err = res.exceptionOrNull()
                    if (err is QuotaExhaustedException) {
                        onQuotaExhausted(err)
                    } else {
                        onError(err?.message ?: "Failed to send message")
                    }
                }
            } finally {
                _isSendingText.value = false
            }
        }
    }

    fun sendImage(
        sender: UserProfile,
        partnerUid: String,
        imageUri: Uri,
        onQuotaUpdated: (SendMessageSecureResult) -> Unit = {},
        onQuotaExhausted: (QuotaExhaustedException) -> Unit = {},
        onSuccess: () -> Unit = {},
        onError: (String) -> Unit
    ) {
        if (_isSendingMedia.value) return
        _isSendingMedia.value = true
        typingController.clearTypingNow()
        val pendingKey = PendingImageMessageKey(
            senderUid = sender.userId,
            partnerUid = partnerUid,
            imageUri = imageUri.toString()
        )
        val clientMessageId = if (pendingImageKey == pendingKey && !pendingImageClientMessageId.isNullOrBlank()) {
            pendingImageClientMessageId!!
        } else {
            generateClientMessageId().also { generated ->
                pendingImageKey = pendingKey
                pendingImageClientMessageId = generated
            }
        }
        viewModelScope.launch {
            try {
                val isConnected = partnerUid !in _blockedIds.value && (
                    partnerUid in _connectedFriendIds.value ||
                        chatRepository.hasMutualConnection(sender.userId, partnerUid)
                    )
                if (!isConnected) {
                    onError("Connect with this member first to start chatting.")
                    return@launch
                }
                val res = chatRepository.sendImageMessage(
                    sender = sender,
                    receiverId = partnerUid,
                    imageUri = imageUri,
                    clientMessageId = clientMessageId,
                    onQuotaResult = onQuotaUpdated
                )
                if (res.isSuccess) {
                    if (pendingImageKey == pendingKey && pendingImageClientMessageId == clientMessageId) {
                        pendingImageKey = null
                        pendingImageClientMessageId = null
                    }
                    SparkSoundManager.playMessageSendSound(getApplication())
                    onSuccess()
                } else {
                    val err = res.exceptionOrNull()
                    if (err is QuotaExhaustedException) {
                        onQuotaExhausted(err)
                    } else {
                        onError(err?.message ?: "Failed to send photo")
                    }
                }
            } finally {
                _isSendingMedia.value = false
            }
        }
    }

    fun onDraftTextChanged(myUid: String, draft: String) {
        val currentPending = pendingTextKey
        if (!_isSendingText.value &&
            currentPending != null &&
            (currentPending.senderUid == myUid || myUid.isBlank()) &&
            draft.trim() != currentPending.text
        ) {
            pendingTextKey = null
            pendingTextClientMessageId = null
        }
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
