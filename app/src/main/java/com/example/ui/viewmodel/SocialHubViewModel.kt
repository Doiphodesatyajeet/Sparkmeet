package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.Connection
import com.example.data.model.FriendRequest
import com.example.data.model.Post
import com.example.data.model.PostComment
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.data.repository.ConnectionRepository
import com.example.data.repository.FeedRepository
import com.example.data.repository.UserRepository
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

class SocialHubViewModel(application: Application) : AndroidViewModel(application) {

    private val userRepository = UserRepository(application)
    private val feedRepository = FeedRepository(application)
    private val connectionRepository = ConnectionRepository()

    private var boundUid: String = ""
    private var feedJob: Job? = null
    private var discoverJob: Job? = null
    private var incomingJob: Job? = null
    private var sentJob: Job? = null
    private var connectionsJob: Job? = null
    private var blockedJob: Job? = null
    private var commentsJob: Job? = null

    private val _rawPosts = MutableStateFlow<List<Post>>(emptyList())
    private val _likedPostIds = MutableStateFlow<Set<String>>(emptySet())
    private val _blockedIds = MutableStateFlow<Set<String>>(emptySet())
    val blockedIds: StateFlow<Set<String>> = _blockedIds.asStateFlow()

    val posts: StateFlow<List<Post>> = combine(_rawPosts, _likedPostIds, _blockedIds) { raw, liked, blocked ->
        raw.filter { it.authorId !in blocked }
            .map { post -> post.copy(isLikedByMe = post.postId in liked) }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _rawDiscoverUsers = MutableStateFlow<List<UserProfile>>(emptyList())
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _selectedInterestFilter = MutableStateFlow<String?>(null)
    val selectedInterestFilter: StateFlow<String?> = _selectedInterestFilter.asStateFlow()

    private val filteredDiscoverUsers: Flow<List<UserProfile>> = combine(
        _rawDiscoverUsers,
        _blockedIds,
        _searchQuery,
        _selectedInterestFilter
    ) { users, blocked, query, interest ->
        val q = query.trim().lowercase()
        users.filter { user ->
            if (user.userId in blocked) return@filter false
            val matchesQuery = q.isBlank() ||
                user.displayName.lowercase().contains(q) ||
                user.displayHandle.lowercase().contains(q) ||
                user.displayLocation.lowercase().contains(q) ||
                user.effectiveBio.lowercase().contains(q) ||
                user.allInterests.any { it.lowercase().contains(q) }
            val matchesInterest = interest == null ||
                user.allInterests.any { it.equals(interest, ignoreCase = true) }
            matchesQuery && matchesInterest
        }
    }

    private val _connectedFriendIds = MutableStateFlow<Set<String>>(emptySet())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val discoverPresenceMap: Flow<Map<String, UserPresence>> = combine(
        filteredDiscoverUsers,
        _connectedFriendIds
    ) { list, connectedIds ->
        list.asSequence()
            .map { it.userId }
            .filter { it.isNotBlank() && it in connectedIds }
            .distinct()
            .take(60)
            .sorted()
            .toList()
    }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) flowOf(emptyMap()) else userRepository.observeUsersPresence(ids)
        }

    val discoverUsers: StateFlow<List<UserProfile>> = combine(
        filteredDiscoverUsers,
        discoverPresenceMap,
        _connectedFriendIds
    ) { users, presenceMap, connectedIds ->
        users.map { user ->
            val live = if (user.userId in connectedIds) presenceMap[user.userId] else null
            if (live != null) {
                user.copy(
                    isOnline = live.isOnline,
                    lastSeen = live.lastSeen.takeIf { it > 0L } ?: 0L
                )
            } else {
                user.copy(isOnline = false, lastSeen = 0L)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _incomingRequests = MutableStateFlow<List<FriendRequest>>(emptyList())
    val incomingRequests: StateFlow<List<FriendRequest>> = _incomingRequests.asStateFlow()

    private val _sentRequests = MutableStateFlow<List<FriendRequest>>(emptyList())
    val sentRequests: StateFlow<List<FriendRequest>> = _sentRequests.asStateFlow()

    private val _connections = MutableStateFlow<List<Connection>>(emptyList())
    val connections: StateFlow<List<Connection>> = _connections.asStateFlow()

    private val _rawFriendProfiles = MutableStateFlow<List<UserProfile>>(emptyList())

    @OptIn(ExperimentalCoroutinesApi::class)
    private val friendPresenceMap: Flow<Map<String, UserPresence>> = _rawFriendProfiles
        .map { list -> list.map { it.userId }.filter { it.isNotBlank() }.distinct().sorted() }
        .distinctUntilChanged()
        .flatMapLatest { ids ->
            if (ids.isEmpty()) flowOf(emptyMap()) else userRepository.observeUsersPresence(ids)
        }

    val friendProfiles: StateFlow<List<UserProfile>> = combine(
        _rawFriendProfiles,
        friendPresenceMap
    ) { friends, presenceMap ->
        friends.map { user ->
            val live = presenceMap[user.userId]
            if (live != null && live.isOnline != user.isOnline) {
                user.copy(isOnline = live.isOnline, lastSeen = live.lastSeen.takeIf { it > 0L } ?: user.lastSeen)
            } else {
                user
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _blockedProfiles = MutableStateFlow<List<UserProfile>>(emptyList())
    val blockedProfiles: StateFlow<List<UserProfile>> = _blockedProfiles.asStateFlow()

    private val _comments = MutableStateFlow<List<PostComment>>(emptyList())
    val comments: StateFlow<List<PostComment>> = _comments.asStateFlow()

    private val _isCreatingPost = MutableStateFlow(false)
    val isCreatingPost: StateFlow<Boolean> = _isCreatingPost.asStateFlow()

    private val _isLoadingFeed = MutableStateFlow(true)
    val isLoadingFeed: StateFlow<Boolean> = _isLoadingFeed.asStateFlow()

    fun bindUser(uid: String) {
        if (uid.isBlank() || uid == boundUid) {
            if (uid.isBlank()) clearState()
            return
        }
        boundUid = uid
        _isLoadingFeed.value = true

        feedJob?.cancel()
        feedJob = viewModelScope.launch {
            feedRepository.observePosts(uid).collect { list ->
                _rawPosts.value = list
                _isLoadingFeed.value = false
                _likedPostIds.value = feedRepository.fetchLikedPostIds(list, uid)
            }
        }

        discoverJob?.cancel()
        discoverJob = viewModelScope.launch {
            userRepository.observeDiscoverUsers(uid).collect { users ->
                _rawDiscoverUsers.value = users
            }
        }

        incomingJob?.cancel()
        incomingJob = viewModelScope.launch {
            connectionRepository.observeIncomingRequests(uid).collect { reqs ->
                _incomingRequests.value = reqs
            }
        }

        sentJob?.cancel()
        sentJob = viewModelScope.launch {
            connectionRepository.observeSentRequests(uid).collect { reqs ->
                _sentRequests.value = reqs
            }
        }

        connectionsJob?.cancel()
        connectionsJob = viewModelScope.launch {
            combine(
                connectionRepository.observeConnections(uid),
                connectionRepository.observeBlockedUserIds(uid)
            ) { conns, blocked ->
                conns to blocked
            }.collect { (conns, blocked) ->
                val filteredConns = conns.filter { conn ->
                    val partnerId = conn.partnerIdFor(uid)
                    partnerId.isNotBlank() && partnerId != uid && partnerId !in blocked
                }
                _connections.value = filteredConns
                _connectedFriendIds.value = filteredConns.map { it.partnerIdFor(uid) }.toSet()
                connectionRepository.syncFriendAccess(uid, filteredConns, blocked)
                val partners = filteredConns.map { conn ->
                    val partnerId = conn.partnerIdFor(uid)
                    userRepository.getUserProfile(partnerId)
                        ?: UserProfile(userId = partnerId, name = "Matang Connect Friend")
                }
                _rawFriendProfiles.value = partners
            }
        }

        blockedJob?.cancel()
        blockedJob = viewModelScope.launch {
            connectionRepository.observeBlockedUserIds(uid).collect { ids ->
                _blockedIds.value = ids
                val profiles = ids.mapNotNull { blockedUid ->
                    userRepository.getUserProfile(blockedUid)
                        ?: UserProfile(userId = blockedUid, name = "Blocked Member")
                }
                _blockedProfiles.value = profiles
            }
        }
    }

    private fun clearState() {
        boundUid = ""
        feedJob?.cancel()
        discoverJob?.cancel()
        incomingJob?.cancel()
        sentJob?.cancel()
        connectionsJob?.cancel()
        blockedJob?.cancel()
        commentsJob?.cancel()
        _rawPosts.value = emptyList()
        _likedPostIds.value = emptySet()
        _rawDiscoverUsers.value = emptyList()
        _incomingRequests.value = emptyList()
        _sentRequests.value = emptyList()
        _connections.value = emptyList()
        _connectedFriendIds.value = emptySet()
        _rawFriendProfiles.value = emptyList()
        _blockedIds.value = emptySet()
        _blockedProfiles.value = emptyList()
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
    }

    fun selectInterestFilter(interest: String?) {
        _selectedInterestFilter.value = if (_selectedInterestFilter.value == interest) null else interest
    }

    fun createPost(
        author: UserProfile,
        caption: String,
        imageUri: Uri?,
        tags: List<String>,
        onResult: (Boolean, String?) -> Unit
    ) {
        viewModelScope.launch {
            _isCreatingPost.value = true
            val res = feedRepository.createPost(author, caption, imageUri, tags)
            _isCreatingPost.value = false
            res.fold(
                onSuccess = { onResult(true, null) },
                onFailure = { err -> onResult(false, err.message ?: "Failed to publish post") }
            )
        }
    }

    fun toggleLike(post: Post, currentUser: UserProfile) {
        val currentlyLiked = post.postId in _likedPostIds.value
        _likedPostIds.value = if (currentlyLiked) _likedPostIds.value - post.postId else _likedPostIds.value + post.postId
        _rawPosts.value = _rawPosts.value.map {
            if (it.postId == post.postId) {
                it.copy(likesCount = (it.likesCount + if (currentlyLiked) -1 else 1).coerceAtLeast(0))
            } else it
        }
        if (!currentlyLiked) {
            SparkSoundManager.playLikeSound(getApplication())
        }
        viewModelScope.launch {
            val res = feedRepository.toggleLike(post, currentUser)
            if (res.isFailure) {
                // Revert optimistic state if Firestore write fails
                _likedPostIds.value = if (currentlyLiked) _likedPostIds.value + post.postId else _likedPostIds.value - post.postId
                _rawPosts.value = _rawPosts.value.map {
                    if (it.postId == post.postId) it.copy(likesCount = post.likesCount) else it
                }
            }
        }
    }

    fun openPostComments(postId: String) {
        commentsJob?.cancel()
        _comments.value = emptyList()
        commentsJob = viewModelScope.launch {
            feedRepository.observeComments(postId).collect { list ->
                _comments.value = list
            }
        }
    }

    fun addComment(post: Post, author: UserProfile, text: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = feedRepository.addComment(post, author, text)
            onResult(res.isSuccess)
        }
    }

    fun deletePost(postId: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = feedRepository.deletePost(postId)
            onResult(res.isSuccess)
        }
    }

    fun sendFriendRequest(sender: UserProfile, receiver: UserProfile, note: String = "", onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val res = connectionRepository.sendFriendRequest(sender, receiver, note)
            res.fold(
                onSuccess = { onResult(true, null) },
                onFailure = { err -> onResult(false, err.message ?: "Failed to send friend request") }
            )
        }
    }

    fun acceptFriendRequest(request: FriendRequest, currentUser: UserProfile, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = connectionRepository.acceptFriendRequest(request, currentUser)
            if (res.isSuccess) {
                SparkSoundManager.playMatchSound(getApplication())
            }
            onResult(res.isSuccess)
        }
    }

    fun declineOrCancelRequest(requestId: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = connectionRepository.declineOrCancelRequest(requestId)
            onResult(res.isSuccess)
        }
    }

    fun removeConnection(myUid: String, partnerUid: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = connectionRepository.removeConnection(myUid, partnerUid)
            onResult(res.isSuccess)
        }
    }

    fun blockUser(myUid: String, targetUid: String, reason: String = "Blocked by user", onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = connectionRepository.blockUser(myUid, targetUid, reason)
            onResult(res.isSuccess)
        }
    }

    fun unblockUser(myUid: String, targetUid: String, onResult: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = connectionRepository.unblockUser(myUid, targetUid)
            onResult(res.isSuccess)
        }
    }

    suspend fun loadUserProfile(uid: String): UserProfile? = userRepository.getUserProfile(uid)

    fun observeUserPresence(uid: String): Flow<UserPresence> = userRepository.observeUserPresence(uid)

    fun isConnectedWith(targetUid: String): Boolean =
        _rawFriendProfiles.value.any { it.userId == targetUid }

    fun hasSentRequestTo(targetUid: String): Boolean =
        _sentRequests.value.any { it.receiverId == targetUid }

    fun incomingRequestFrom(targetUid: String): FriendRequest? =
        _incomingRequests.value.firstOrNull { it.senderId == targetUid }
}
