package com.example.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.config.DevNoticeManager
import com.example.config.DevNoticeUiState
import com.example.config.FirebaseDevNoticeRemoteSource
import com.example.config.SharedPreferencesDevNoticeDismissStore
import com.example.data.model.AppNotification
import com.example.data.model.FeedbackCategory
import com.example.data.model.InAppFeedbackSubmissionState
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.PremiumProfileDecoration
import com.example.data.model.PremiumThemeStyle
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.ThemePreferenceManager
import com.example.data.presence.PresenceCoordinator
import com.example.data.repository.AuthRepository
import com.example.data.repository.NotificationRepository
import com.example.data.repository.SafetyRepository
import com.example.data.repository.UserRepository
import java.util.UUID
import com.example.util.SparkSoundManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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

class AppSessionViewModel(application: Application) : AndroidViewModel(application) {

    private val authRepository = AuthRepository(application)
    private val userRepository = UserRepository(application)
    private val presenceCoordinator = PresenceCoordinator(userRepository.createPresenceBackend())
    private val notificationRepository = NotificationRepository()
    private val safetyRepository = SafetyRepository()
    private val inAppFeedbackCoordinator = InAppFeedbackCoordinator(
        submitBlock = { category, message, clientSubmissionId ->
            safetyRepository.submitInAppFeedback(category, message, clientSubmissionId)
        },
        scope = viewModelScope
    )
    val feedbackSubmissionState: StateFlow<InAppFeedbackSubmissionState> = inAppFeedbackCoordinator.state
    private val preferenceManager = ThemePreferenceManager(application)

    private val devNoticeManager = DevNoticeManager(
        remoteSource = FirebaseDevNoticeRemoteSource(application),
        dismissStore = SharedPreferencesDevNoticeDismissStore(application)
    )

    val devNoticeState: StateFlow<DevNoticeUiState> = devNoticeManager.uiState

    val themeMode: StateFlow<ThemeMode> = preferenceManager.themeMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, ThemeMode.SYSTEM)

    val soundEnabled: StateFlow<Boolean> = preferenceManager.soundEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    val onboardingSeen: StateFlow<Boolean> = preferenceManager.onboardingSeen
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val notificationPermissionPrompted: StateFlow<Boolean?> = preferenceManager.notificationPermissionPrompted
        .map<Boolean, Boolean?> { it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val _isAuthenticated = MutableStateFlow(authRepository.currentFirebaseUser != null)
    val isAuthenticated: StateFlow<Boolean> = _isAuthenticated.asStateFlow()

    private val _isAuthCheckCompleted = MutableStateFlow(false)
    val isAuthCheckCompleted: StateFlow<Boolean> = _isAuthCheckCompleted.asStateFlow()

    private val _isAuthLoading = MutableStateFlow(false)
    val isAuthLoading: StateFlow<Boolean> = _isAuthLoading.asStateFlow()

    private val _isProfileSaving = MutableStateFlow(false)
    val isProfileSaving: StateFlow<Boolean> = _isProfileSaving.asStateFlow()

    private val _currentUser = MutableStateFlow(UserProfile())
    val currentUser: StateFlow<UserProfile> = _currentUser.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val premiumThemeStyle: StateFlow<PremiumThemeStyle> = combine(_isAuthenticated, _currentUser) { auth, user ->
        if (auth) user.userId.trim() else ""
    }.distinctUntilChanged()
        .flatMapLatest { uid -> preferenceManager.observePremiumThemeStyle(uid) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PremiumThemeStyle.OBSIDIAN_GOLD)

    @OptIn(ExperimentalCoroutinesApi::class)
    val premiumAvatarFrame: StateFlow<PremiumAvatarFrame> = combine(_isAuthenticated, _currentUser) { auth, user ->
        if (auth) user.userId.trim() else ""
    }.distinctUntilChanged()
        .flatMapLatest { uid -> preferenceManager.observePremiumAvatarFrame(uid) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PremiumAvatarFrame.CLASSIC_GOLD)

    @OptIn(ExperimentalCoroutinesApi::class)
    val premiumProfileDecoration: StateFlow<PremiumProfileDecoration> = combine(_isAuthenticated, _currentUser) { auth, user ->
        if (auth) user.userId.trim() else ""
    }.distinctUntilChanged()
        .flatMapLatest { uid -> preferenceManager.observePremiumProfileDecoration(uid) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, PremiumProfileDecoration.STANDARD)

    @OptIn(ExperimentalCoroutinesApi::class)
    val currentUserPresence: StateFlow<UserPresence> = combine(_isAuthenticated, _currentUser) { auth, user ->
        if (auth) user.userId else ""
    }.distinctUntilChanged()
        .flatMapLatest { uid ->
            if (uid.isBlank()) flowOf(UserPresence()) else userRepository.observeUserPresence(uid)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UserPresence())

    private val _notifications = MutableStateFlow<List<AppNotification>>(emptyList())
    val notifications: StateFlow<List<AppNotification>> = _notifications.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    private val _pendingDeepLink = MutableStateFlow<Pair<String, String>?>(null)
    val pendingDeepLink: StateFlow<Pair<String, String>?> = _pendingDeepLink.asStateFlow()

    private var profileJob: Job? = null
    private var notificationsJob: Job? = null
    private var observedUid: String? = null
    private var cachedPrivateBirthDate: String = ""

    init {
        viewModelScope.launch {
            devNoticeManager.refresh()
        }
        viewModelScope.launch {
            authRepository.observeAuthUser().collect { firebaseUser ->
                if (firebaseUser == null) {
                    observedUid = null
                    cachedPrivateBirthDate = ""
                    profileJob?.cancel()
                    notificationsJob?.cancel()
                    presenceCoordinator.setAuthenticatedUser(null)
                    _isAuthenticated.value = false
                    _currentUser.value = UserProfile()
                    _notifications.value = emptyList()
                    _isAuthCheckCompleted.value = true
                } else {
                    _isAuthenticated.value = true
                    presenceCoordinator.setAuthenticatedUser(firebaseUser.uid)
                    if (observedUid != firebaseUser.uid) {
                        observedUid = firebaseUser.uid
                        bindUserSession(firebaseUser.uid)
                    }
                }
            }
        }
    }

    private fun bindUserSession(uid: String) {
        viewModelScope.launch {
            try {
                val fbUser = authRepository.currentFirebaseUser
                if (fbUser != null) {
                    val ensured = authRepository.ensureUserRecordOnSignIn(fbUser)
                    val resolvedBirthDate = ensured.effectiveBirthDate.ifBlank { cachedPrivateBirthDate }
                    _currentUser.value = if (resolvedBirthDate.isNotBlank()) {
                        ensured.copy(birthDate = resolvedBirthDate)
                    } else {
                        ensured
                    }
                    authRepository.syncFcmToken(uid, fbUser.email.orEmpty())
                }
                val privateBirthDate = userRepository.getPrivateBirthDate(uid)
                cachedPrivateBirthDate = privateBirthDate
                if (privateBirthDate.isNotBlank() && _currentUser.value.userId == uid) {
                    _currentUser.value = _currentUser.value.copy(birthDate = privateBirthDate)
                }
            } catch (_: Exception) {}
            _isAuthCheckCompleted.value = true
        }

        profileJob?.cancel()
        profileJob = viewModelScope.launch {
            userRepository.observeUserProfile(uid).collect { profile ->
                if (profile != null) {
                    val resolvedBirthDate = profile.effectiveBirthDate.ifBlank { cachedPrivateBirthDate }
                    _currentUser.value = if (resolvedBirthDate.isNotBlank()) {
                        profile.copy(birthDate = resolvedBirthDate)
                    } else {
                        profile
                    }
                }
            }
        }

        notificationsJob?.cancel()
        notificationsJob = viewModelScope.launch {
            notificationRepository.observeNotifications(uid).collect { list ->
                _notifications.value = list
            }
        }
    }

    fun signInWithGoogleIdToken(idToken: String, onResult: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            _isAuthLoading.value = true
            val result = authRepository.signInWithGoogleIdToken(idToken)
            _isAuthLoading.value = false
            result.fold(
                onSuccess = { profile ->
                    _currentUser.value = profile
                    _isAuthenticated.value = true
                    _isAuthCheckCompleted.value = true
                    presenceCoordinator.setAuthenticatedUser(profile.userId)
                    onResult(true, null)
                },
                onFailure = { err ->
                    onResult(false, err.message ?: "Google Sign-In failed")
                }
            )
        }
    }

    fun saveOnboardingStepProgress(
        stepCompleted: Int,
        name: String,
        username: String,
        birthDate: String,
        gender: String,
        interestedIn: String,
        city: String,
        country: String,
        interests: List<String>,
        bio: String,
        newPhotoUri: Uri?,
        clearPhoto: Boolean,
        onComplete: (Boolean) -> Unit
    ) {
        val uid = authRepository.currentUserId ?: return onComplete(false)
        val snapshot = _currentUser.value
        viewModelScope.launch {
            _isProfileSaving.value = true
            val result = userRepository.saveOnboardingStepProgress(
                uid = uid,
                currentProfile = snapshot,
                stepCompleted = stepCompleted,
                name = name,
                username = username,
                birthDate = birthDate,
                gender = gender,
                interestedIn = interestedIn,
                city = city,
                country = country,
                interests = interests,
                bio = bio,
                newPhotoUri = newPhotoUri,
                clearPhoto = clearPhoto
            )
            _isProfileSaving.value = false
            result.fold(
                onSuccess = { updated ->
                    if (updated.effectiveBirthDate.isNotBlank()) {
                        cachedPrivateBirthDate = updated.effectiveBirthDate
                    }
                    _currentUser.value = updated
                    onComplete(true)
                },
                onFailure = { err ->
                    showMessage(err.message ?: "Could not save progress. Please try again.")
                    onComplete(false)
                }
            )
        }
    }

    fun saveProfile(
        name: String,
        username: String,
        city: String,
        country: String,
        bio: String,
        interests: List<String>,
        occupation: String,
        education: String,
        newPhotoUri: Uri?,
        gender: String = "",
        birthDate: String = "",
        interestedIn: String = _currentUser.value.interestedIn,
        clearPhoto: Boolean = false,
        onComplete: (Boolean) -> Unit
    ) {
        val uid = authRepository.currentUserId ?: return onComplete(false)
        viewModelScope.launch {
            _isProfileSaving.value = true
            val result = userRepository.saveProfile(
                uid = uid,
                name = name,
                username = username,
                city = city,
                country = country,
                bio = bio,
                interests = interests,
                occupation = occupation,
                education = education,
                existingPhotoUrl = _currentUser.value.primaryPhotoUrl,
                newPhotoUri = newPhotoUri,
                gender = gender,
                birthDate = birthDate,
                interestedIn = interestedIn,
                clearPhoto = clearPhoto
            )
            _isProfileSaving.value = false
            result.fold(
                onSuccess = { updated ->
                    cachedPrivateBirthDate = updated.effectiveBirthDate
                    _currentUser.value = updated
                    showMessage("Profile saved!")
                    onComplete(true)
                },
                onFailure = { err ->
                    showMessage(err.message ?: "Could not save profile")
                    onComplete(false)
                }
            )
        }
    }

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            preferenceManager.setThemeMode(mode)
        }
    }

    fun setSoundEnabled(enabled: Boolean) {
        viewModelScope.launch {
            preferenceManager.setSoundEnabled(enabled)
            SparkSoundManager.setSoundEnabled(getApplication(), enabled)
        }
    }

    fun markOnboardingSeen() {
        viewModelScope.launch {
            preferenceManager.setOnboardingSeen(true)
        }
    }

    fun markNotificationPermissionPrompted() {
        viewModelScope.launch {
            preferenceManager.setNotificationPermissionPrompted(true)
        }
    }

    fun syncFcmTokenNow() {
        val fbUser = authRepository.currentFirebaseUser ?: return
        authRepository.syncFcmToken(fbUser.uid, fbUser.email.orEmpty())
    }

    fun dismissDevNotice() {
        devNoticeManager.dismiss()
    }

    fun refreshDevNotice() {
        viewModelScope.launch {
            devNoticeManager.refresh()
        }
    }

    fun markAllNotificationsRead() {
        val uid = authRepository.currentUserId ?: return
        viewModelScope.launch {
            notificationRepository.markAllRead(uid)
        }
    }

    fun markNotificationRead(notificationId: String) {
        val uid = authRepository.currentUserId ?: return
        viewModelScope.launch {
            notificationRepository.markRead(uid, notificationId)
        }
    }

    fun submitReport(
        reportedUserId: String,
        reportedPostId: String = "",
        reason: String,
        details: String = ""
    ) {
        val uid = authRepository.currentUserId ?: return
        viewModelScope.launch {
            val res = safetyRepository.submitReport(uid, reportedUserId, reportedPostId, reason, details)
            res.fold(
                onSuccess = { showMessage("Report submitted. Thank you for keeping SparkMeet safe.") },
                onFailure = { showMessage("Failed to submit report. Please try again.") }
            )
        }
    }

    fun submitInAppFeedback(
        category: FeedbackCategory,
        message: String,
        clientSubmissionId: String = UUID.randomUUID().toString()
    ) {
        if (authRepository.currentUserId.isNullOrBlank()) {
            showMessage("Please sign in to send feedback.")
            return
        }
        inAppFeedbackCoordinator.submit(
            category = category,
            message = message,
            clientSubmissionId = clientSubmissionId
        )
    }

    fun resetFeedbackSubmissionState() {
        inAppFeedbackCoordinator.reset()
    }

    fun onAppForegroundChanged(isForeground: Boolean) {
        presenceCoordinator.setAppForeground(isForeground)
    }

    fun updateUserPresence(online: Boolean) {
        onAppForegroundChanged(online)
    }

    fun handleDeepLink(targetScreen: String?, targetUid: String?) {
        if (!targetScreen.isNullOrBlank()) {
            _pendingDeepLink.value = targetScreen to targetUid.orEmpty()
        }
    }

    fun consumeDeepLink() {
        _pendingDeepLink.value = null
    }

    fun signOut(onDone: () -> Unit = {}) {
        viewModelScope.launch {
            val uid = authRepository.currentUserId ?: currentUser.value.userId
            presenceCoordinator.prepareForSignOut(uid)
            authRepository.signOut()
            cachedPrivateBirthDate = ""
            _isAuthenticated.value = false
            _currentUser.value = UserProfile()
            _notifications.value = emptyList()
            onDone()
        }
    }

    fun deleteAccount(onComplete: (Boolean, String?) -> Unit) {
        viewModelScope.launch {
            val uid = authRepository.currentUserId ?: currentUser.value.userId
            presenceCoordinator.prepareForSignOut(uid)
            val result = authRepository.deleteAccount()
            result.fold(
                onSuccess = {
                    cachedPrivateBirthDate = ""
                    _isAuthenticated.value = false
                    _currentUser.value = UserProfile()
                    _notifications.value = emptyList()
                    onComplete(true, null)
                },
                onFailure = { err ->
                    onComplete(false, err.message ?: "Account deletion failed")
                }
            )
        }
    }

    override fun onCleared() {
        presenceCoordinator.setAppForeground(false)
        super.onCleared()
    }

    fun showMessage(msg: String) {
        _feedbackMessage.value = msg
    }

    fun clearMessage() {
        _feedbackMessage.value = null
    }

    fun setPremiumThemeStyle(style: PremiumThemeStyle) {
        val uid = (authRepository.currentUserId ?: observedUid ?: _currentUser.value.userId).trim()
        if (uid.isBlank()) return
        viewModelScope.launch {
            preferenceManager.setPremiumThemeStyle(style, uid)
        }
    }

    fun setPremiumAvatarFrame(frame: PremiumAvatarFrame) {
        val uid = (authRepository.currentUserId ?: observedUid ?: _currentUser.value.userId).trim()
        if (uid.isBlank()) return
        viewModelScope.launch {
            preferenceManager.setPremiumAvatarFrame(frame, uid)
        }
    }

    fun setPremiumProfileDecoration(decoration: PremiumProfileDecoration) {
        val uid = (authRepository.currentUserId ?: observedUid ?: _currentUser.value.userId).trim()
        if (uid.isBlank()) return
        viewModelScope.launch {
            preferenceManager.setPremiumProfileDecoration(decoration, uid)
        }
    }
}
