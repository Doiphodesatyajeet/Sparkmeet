package com.example.ui.viewmodel

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.ads.AdMobManager
import com.example.billing.PlayBillingClientBackend
import com.example.billing.PlayBillingCoordinator
import com.example.billing.SubscriptionVerificationResult
import com.example.data.model.AdEntitlementState
import com.example.data.model.EntitlementResolutionState
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.MonetizationLimits
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumPlanOption
import com.example.data.model.ProfileLike
import com.example.data.model.ProfileVisitor
import com.example.data.model.PurchaseFlowState
import com.example.data.model.QuotaExhaustedException
import com.example.data.model.QuotaStatus
import com.example.data.model.RewardVerificationPendingException
import com.example.data.model.RewardedAdPurpose
import com.example.data.model.RewardedAdSessionResult
import com.example.data.model.RewardedVerificationState
import com.example.data.model.SendMessageSecureResult
import com.example.data.model.SwipeActionResult
import com.example.data.model.UserProfile
import com.example.data.repository.CloudflareWorkerSubscriptionVerifier
import com.example.data.repository.MonetizationRepository
import com.example.data.repository.PremiumRepository
import com.example.data.repository.PremiumSocialRepository
import com.example.data.repository.ServerAwareBillingGateway
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class PremiumViewModel(application: Application) : AndroidViewModel(application) {

    private val premiumRepository = PremiumRepository()
    private val premiumSocialRepository = PremiumSocialRepository()
    internal var monetizationRepository = MonetizationRepository()
    internal var pendingRecheckDelaysMs: List<Long> = listOf(3000L, 4000L, 6000L, 7000L)
    private val verifier = CloudflareWorkerSubscriptionVerifier()
    private val rawBillingBackend = PlayBillingClientBackend(application)
    private val billingBackend = ServerAwareBillingGateway(
        delegate = rawBillingBackend,
        isServerAcknowledged = verifier::isAcknowledgedByServer
    )

    private var boundUid: String = ""
    private var entitlementJob: Job? = null
    private var visitorsJob: Job? = null
    private var likesJob: Job? = null
    private var sentLikesJob: Job? = null
    private var quotaJob: Job? = null
    private var rewardedJob: Job? = null
    private var pendingRecheckJob: Job? = null
    private var resumeVerifyJob: Job? = null
    private var expiryWatcherJob: Job? = null
    private var resumeVerificationGeneration: Long = 0L
    private var quotaRequestGeneration: Long = 0L
    private var entitlementRequestGeneration: Long = 0L
    private var verifiedActivationFloorMs: Long = 0L
    private var isEntitlementRefreshInFlight: Boolean = false
    private var isResumeVerificationInFlight: Boolean = false

    private val _entitlementState = MutableStateFlow(PremiumEntitlementState())
    val entitlementState: StateFlow<PremiumEntitlementState> = _entitlementState.asStateFlow()

    private val _isPremiumActiveFlow = MutableStateFlow(false)
    val isPremiumActiveFlow: StateFlow<Boolean> = _isPremiumActiveFlow.asStateFlow()

    private val _quotaStatus = MutableStateFlow(QuotaStatus())
    val quotaStatus: StateFlow<QuotaStatus> = _quotaStatus.asStateFlow()

    private val _entitlementResolutionState = MutableStateFlow(EntitlementResolutionState.UNKNOWN)
    val entitlementResolutionState: StateFlow<EntitlementResolutionState> =
        _entitlementResolutionState.asStateFlow()

    private val _adEntitlementState = MutableStateFlow(AdEntitlementState.UNRESOLVED)
    val adEntitlementState: StateFlow<AdEntitlementState> = _adEntitlementState.asStateFlow()

    companion object {
        fun resolveEntitlementResolutionState(
            boundUid: String,
            entitlement: PremiumEntitlementState,
            quotaStatus: QuotaStatus,
            isLoadingEntitlement: Boolean = false
        ): EntitlementResolutionState {
            if (boundUid.isBlank()) return EntitlementResolutionState.UNKNOWN
            if (entitlement.userId.isNotBlank() && entitlement.userId != boundUid) {
                return EntitlementResolutionState.UNKNOWN
            }
            // Active unexpired Premium (even from local cache) or server-confirmed Premium quota
            // must immediately keep all ads disabled.
            if (entitlement.isActive || (quotaStatus.isLoaded && quotaStatus.isPremium)) {
                return EntitlementResolutionState.RESOLVED_PREMIUM
            }
            if (entitlement.verificationError) {
                return EntitlementResolutionState.ERROR
            }
            if (isLoadingEntitlement) {
                return EntitlementResolutionState.LOADING
            }
            val uidMatches = entitlement.userId == boundUid
            val isFirestoreServerFree =
                uidMatches &&
                    entitlement.isLoaded &&
                    !entitlement.isFromCache &&
                    !entitlement.isExpired
            val isWorkerServerFree =
                uidMatches &&
                    quotaStatus.isLoaded &&
                    !quotaStatus.isPremium
            if (isFirestoreServerFree || isWorkerServerFree) {
                return EntitlementResolutionState.RESOLVED_FREE
            }
            return EntitlementResolutionState.LOADING
        }

        fun resolveAdEntitlementState(
            boundUid: String,
            entitlement: PremiumEntitlementState,
            quotaStatus: QuotaStatus,
            isLoadingEntitlement: Boolean = false
        ): AdEntitlementState = when (
            resolveEntitlementResolutionState(
                boundUid = boundUid,
                entitlement = entitlement,
                quotaStatus = quotaStatus,
                isLoadingEntitlement = isLoadingEntitlement
            )
        ) {
            EntitlementResolutionState.RESOLVED_PREMIUM -> AdEntitlementState.PREMIUM
            EntitlementResolutionState.RESOLVED_FREE -> AdEntitlementState.FREE
            EntitlementResolutionState.UNKNOWN,
            EntitlementResolutionState.LOADING,
            EntitlementResolutionState.ERROR -> AdEntitlementState.UNRESOLVED
        }
    }

    private fun syncAdEntitlementState() {
        val resolution = resolveEntitlementResolutionState(
            boundUid = boundUid,
            entitlement = _entitlementState.value,
            quotaStatus = _quotaStatus.value,
            isLoadingEntitlement = isEntitlementRefreshInFlight || isResumeVerificationInFlight
        )
        _entitlementResolutionState.value = resolution
        _adEntitlementState.value = when (resolution) {
            EntitlementResolutionState.RESOLVED_PREMIUM -> AdEntitlementState.PREMIUM
            EntitlementResolutionState.RESOLVED_FREE -> AdEntitlementState.FREE
            EntitlementResolutionState.UNKNOWN,
            EntitlementResolutionState.LOADING,
            EntitlementResolutionState.ERROR -> AdEntitlementState.UNRESOLVED
        }
    }

    private val _activeLimitPopup = MutableStateFlow<LimitPopupTrigger?>(null)
    val activeLimitPopup: StateFlow<LimitPopupTrigger?> = _activeLimitPopup.asStateFlow()

    private val _isRewardedFlowBusy = MutableStateFlow(false)
    val isRewardedFlowBusy: StateFlow<Boolean> = _isRewardedFlowBusy.asStateFlow()

    private val _rewardedVerificationState =
        MutableStateFlow<RewardedVerificationState>(RewardedVerificationState.Idle)
    val rewardedVerificationState: StateFlow<RewardedVerificationState> =
        _rewardedVerificationState.asStateFlow()

    private val _profileVisitors = MutableStateFlow<List<ProfileVisitor>>(emptyList())
    val profileVisitors: StateFlow<List<ProfileVisitor>> = _profileVisitors.asStateFlow()

    private val _profileLikes = MutableStateFlow<List<ProfileLike>>(emptyList())
    val profileLikes: StateFlow<List<ProfileLike>> = _profileLikes.asStateFlow()

    private val _sentProfileLikeIds = MutableStateFlow<Set<String>>(emptySet())
    val sentProfileLikeIds: StateFlow<Set<String>> = _sentProfileLikeIds.asStateFlow()

    private var latestBlockedIds: Set<String> = emptySet()
    private val inFlightProfileLikes = mutableSetOf<String>()
    private val inFlightSwipes = mutableSetOf<String>()

    /**
     * Tracks client-side rewarded-ad bonus swipes granted in the current session after AdMob's
     * OnUserEarnedRewardListener fires.
     *
     * Security Notice: Client-side rewards are NOT tamper-proof and must NOT be treated as
     * secure server-verified entitlements.
     */
    private var clientGrantedBonusSwipes: Int = 0

    private val billingCoordinator = PlayBillingCoordinator(
        packageName = application.packageName,
        gateway = billingBackend,
        verifier = verifier,
        scope = viewModelScope,
        onEntitlementUpdated = {
            val uid = boundUid
            if (uid.isNotBlank()) {
                val refreshed = premiumRepository.refreshPremiumEntitlement(uid)
                if (boundUid == uid) {
                    applyServerRefreshedEntitlement(refreshed)
                    refreshQuotaStatus()
                }
            }
        },
        onVerifiedSubscriptionActivated = { verified ->
            applyVerifiedPurchaseActivation(verified)
        }
    )

    val planOptions: StateFlow<List<PremiumPlanOption>> = billingCoordinator.planOptions
    val purchaseState: StateFlow<PurchaseFlowState> = billingCoordinator.purchaseState
    val isPlayStoreReady: StateFlow<Boolean> = billingCoordinator.isPlayStoreReady

    init {
        viewModelScope.launch {
            billingCoordinator.loadCatalog()
        }
    }

    fun bindUser(uid: String, blockedIdsFlow: StateFlow<Set<String>>) {
        if (uid.isBlank()) {
            clearState()
            return
        }
        if (uid == boundUid) return
        boundUid = uid
        resumeVerificationGeneration += 1L
        quotaRequestGeneration += 1L
        entitlementRequestGeneration += 1L
        isEntitlementRefreshInFlight = true
        isResumeVerificationInFlight = false
        clientGrantedBonusSwipes = 0
        verifiedActivationFloorMs = 0L
        resumeVerifyJob?.cancel()
        resumeVerifyJob = null
        expiryWatcherJob?.cancel()
        expiryWatcherJob = null
        quotaJob?.cancel()
        quotaJob = null
        _entitlementState.value = PremiumEntitlementState(userId = uid)
        _isPremiumActiveFlow.value = false
        _quotaStatus.value = QuotaStatus()
        syncAdEntitlementState()
        billingCoordinator.bindUser(uid)

        entitlementJob?.cancel()
        entitlementJob = viewModelScope.launch {
            var previousActive = false
            premiumRepository.observePremiumEntitlement(uid).collect { state ->
                if (boundUid != uid) return@collect
                if (state.verificationError || (state.isLoaded && !state.isFromCache) || state.isActive) {
                    isEntitlementRefreshInFlight = false
                }
                val activeNow = state.isActive
                val now = System.currentTimeMillis()
                val protectedByVerifiedActivation =
                    !activeNow && state.isFromCache && verifiedActivationFloorMs > now
                if (protectedByVerifiedActivation) {
                    syncAdEntitlementState()
                    return@collect
                }
                _entitlementState.value = state
                if (activeNow) {
                    verifiedActivationFloorMs = maxOf(verifiedActivationFloorMs, state.premiumExpiryDateMs)
                    onActivePremiumApplied(state.premiumExpiryDateMs)
                } else {
                    if (!state.isFromCache && !state.verificationError && state.isLoaded) {
                        verifiedActivationFloorMs = 0L
                    }
                    val wasActive = previousActive || _isPremiumActiveFlow.value
                    _isPremiumActiveFlow.value = false
                    expiryWatcherJob?.cancel()
                    expiryWatcherJob = null
                    if (wasActive) {
                        isEntitlementRefreshInFlight = true
                        _quotaStatus.value = _quotaStatus.value.copy(
                            isPremium = false,
                            premiumExpiryDateMs = state.premiumExpiryDateMs,
                            isLoaded = false
                        )
                        refreshQuotaStatus()
                    }
                    syncAdEntitlementState()
                }
                previousActive = activeNow
            }
        }

        refreshQuotaStatus()

        sentLikesJob?.cancel()
        sentLikesJob = viewModelScope.launch {
            premiumSocialRepository.observeSentProfileLikeIds(uid).collect { ids ->
                _sentProfileLikeIds.value = ids
            }
        }

        visitorsJob?.cancel()
        visitorsJob = viewModelScope.launch {
            combine(_isPremiumActiveFlow, blockedIdsFlow) { isActive, blocked ->
                latestBlockedIds = blocked
                isActive to blocked
            }
                .distinctUntilChanged()
                .collectLatest { (isActive, blocked) ->
                    if (!isActive) {
                        _profileVisitors.value = emptyList()
                    } else {
                        premiumSocialRepository.observeProfileVisitors(uid, true, blocked).collect { list ->
                            _profileVisitors.value = list
                        }
                    }
                }
        }

        likesJob?.cancel()
        likesJob = viewModelScope.launch {
            combine(_isPremiumActiveFlow, blockedIdsFlow) { isActive, blocked ->
                latestBlockedIds = blocked
                isActive to blocked
            }
                .distinctUntilChanged()
                .collectLatest { (isActive, blocked) ->
                    if (!isActive) {
                        _profileLikes.value = emptyList()
                    } else {
                        premiumSocialRepository.observeIncomingProfileLikes(uid, true, blocked).collect { list ->
                            _profileLikes.value = list
                        }
                    }
                }
        }
    }

    internal fun applyVerifiedPurchaseActivation(verified: SubscriptionVerificationResult) {
        val uid = boundUid
        val now = System.currentTimeMillis()
        if (uid.isBlank() || !verified.isActive || verified.expiryTimeMs <= now) return

        isEntitlementRefreshInFlight = false
        verifiedActivationFloorMs = maxOf(verifiedActivationFloorMs, verified.expiryTimeMs)
        _entitlementState.value = PremiumEntitlementState(
            userId = uid,
            isPremiumFlag = true,
            premiumStatusFlag = true,
            premiumType = verified.subscriptionType.ifBlank {
                verified.productId.ifBlank { "MATANG_PREMIUM" }
            },
            premiumExpiryDateMs = verified.expiryTimeMs,
            isLoaded = true,
            verificationError = false,
            isFromCache = false
        )
        onActivePremiumApplied(verified.expiryTimeMs)
    }

    internal fun applyServerRefreshedEntitlement(refreshed: PremiumEntitlementState) {
        val now = System.currentTimeMillis()
        if (refreshed.isLoaded && !refreshed.verificationError) {
            if (refreshed.isActive) {
                isEntitlementRefreshInFlight = false
                verifiedActivationFloorMs = maxOf(verifiedActivationFloorMs, refreshed.premiumExpiryDateMs)
                _entitlementState.value = refreshed
                onActivePremiumApplied(refreshed.premiumExpiryDateMs)
            } else if (!refreshed.isFromCache) {
                isEntitlementRefreshInFlight = false
                verifiedActivationFloorMs = 0L
                _entitlementState.value = refreshed
                _isPremiumActiveFlow.value = false
                expiryWatcherJob?.cancel()
                expiryWatcherJob = null
                _quotaStatus.value = _quotaStatus.value.copy(
                    isPremium = false,
                    premiumExpiryDateMs = refreshed.premiumExpiryDateMs
                )
                syncAdEntitlementState()
            } else {
                syncAdEntitlementState()
            }
        } else if (verifiedActivationFloorMs <= now && !_entitlementState.value.isActive) {
            syncAdEntitlementState()
        }
    }

    private fun onActivePremiumApplied(expiryMs: Long) {
        clientGrantedBonusSwipes = 0
        rewardedJob?.cancel()
        rewardedJob = null
        pendingRecheckJob?.cancel()
        pendingRecheckJob = null
        _isRewardedFlowBusy.value = false
        _rewardedVerificationState.value = RewardedVerificationState.Idle
        _activeLimitPopup.value = null
        _quotaStatus.value = _quotaStatus.value.copy(
            isPremium = true,
            premiumExpiryDateMs = expiryMs,
            remainingSwipes = -1,
            remainingMessages = -1,
            bonusSwipesCount = 0,
            bonusMessagesCount = 0,
            isLoaded = true
        )
        _isPremiumActiveFlow.value = true
        scheduleExpiryWatcher(boundUid, expiryMs)
        syncAdEntitlementState()
    }

    private fun scheduleExpiryWatcher(uid: String, expiryMs: Long) {
        expiryWatcherJob?.cancel()
        expiryWatcherJob = null
        if (uid.isBlank() || expiryMs <= 0L) return
        expiryWatcherJob = viewModelScope.launch {
            while (true) {
                val remainingMs = expiryMs - System.currentTimeMillis()
                if (remainingMs <= 0L) break
                delay(minOf(remainingMs, 86_400_000L))
            }
            if (boundUid != uid) return@launch
            verifiedActivationFloorMs = 0L
            isEntitlementRefreshInFlight = true
            _isPremiumActiveFlow.value = false
            _entitlementState.value = _entitlementState.value.copy(isLoaded = false)
            _quotaStatus.value = _quotaStatus.value.copy(
                isPremium = false,
                isLoaded = false
            )
            syncAdEntitlementState()
            refreshEntitlementIfNeeded(force = true)
            refreshQuotaStatus()
        }
    }

    fun refreshEntitlementIfNeeded(force: Boolean = false) {
        val uid = boundUid
        if (uid.isBlank()) return
        val current = _entitlementState.value
        val needsExpiryRecheck = !current.isActive && current.premiumExpiryDateMs > 0L &&
            current.premiumExpiryDateMs <= System.currentTimeMillis()
        if (force || !current.isLoaded || current.verificationError || current.isFromCache || needsExpiryRecheck) {
            val reqGen = ++entitlementRequestGeneration
            isEntitlementRefreshInFlight = true
            syncAdEntitlementState()
            viewModelScope.launch {
                try {
                    val refreshed = premiumRepository.refreshPremiumEntitlement(uid)
                    if (boundUid != uid || reqGen != entitlementRequestGeneration) return@launch
                    isEntitlementRefreshInFlight = false
                    if (refreshed.isLoaded) {
                        applyServerRefreshedEntitlement(refreshed)
                    } else if (refreshed.verificationError && !current.isActive &&
                        verifiedActivationFloorMs <= System.currentTimeMillis()
                    ) {
                        _entitlementState.value = current.copy(verificationError = true)
                        _isPremiumActiveFlow.value = false
                        syncAdEntitlementState()
                    } else {
                        syncAdEntitlementState()
                    }
                } finally {
                    if (boundUid == uid && reqGen == entitlementRequestGeneration && isEntitlementRefreshInFlight) {
                        isEntitlementRefreshInFlight = false
                        syncAdEntitlementState()
                    }
                }
            }
        }
    }

    /**
     * Performs a fresh server entitlement verification before App Open Ads are allowed on resume.
     * Guarantees synchronous App Open Ads never show before async verification completes, and
     * preserves unexpired cached Premium entitlement if the network is temporarily unavailable.
     */
    fun verifyEntitlementOnResume(onVerified: (AdEntitlementState) -> Unit) {
        val uid = boundUid
        if (uid.isBlank()) {
            isResumeVerificationInFlight = false
            _entitlementResolutionState.value = EntitlementResolutionState.UNKNOWN
            _adEntitlementState.value = AdEntitlementState.UNRESOLVED
            onVerified(AdEntitlementState.UNRESOLVED)
            return
        }

        resumeVerifyJob?.cancel()
        val checkSeq = ++resumeVerificationGeneration
        if (!_entitlementState.value.isActive) {
            isResumeVerificationInFlight = true
            syncAdEntitlementState()
        }
        resumeVerifyJob = viewModelScope.launch {
            val refreshed = premiumRepository.refreshPremiumEntitlement(uid)
            applyResumeVerificationResult(uid, checkSeq, refreshed, onVerified)
        }
    }

    internal fun applyResumeVerificationResult(
        uid: String,
        checkSeq: Long,
        refreshed: PremiumEntitlementState,
        onVerified: (AdEntitlementState) -> Unit
    ) {
        if (boundUid != uid || checkSeq != resumeVerificationGeneration) return

        isResumeVerificationInFlight = false
        isEntitlementRefreshInFlight = false
        val current = _entitlementState.value
        if (refreshed.isLoaded) {
            _entitlementState.value = refreshed
            if (refreshed.isActive) {
                verifiedActivationFloorMs = maxOf(verifiedActivationFloorMs, refreshed.premiumExpiryDateMs)
                onActivePremiumApplied(refreshed.premiumExpiryDateMs)
            } else {
                verifiedActivationFloorMs = 0L
                expiryWatcherJob?.cancel()
                expiryWatcherJob = null
                _isPremiumActiveFlow.value = false
                if (_quotaStatus.value.isPremium) {
                    // Server confirmed subscription is no longer active; clear stale in-memory flag.
                    _quotaStatus.value = _quotaStatus.value.copy(
                        isPremium = false,
                        isLoaded = false
                    )
                    refreshQuotaStatus()
                }
            }
        } else if (!current.isActive) {
            // Offline or server failure while not actively Premium: fail closed so no ads show.
            _entitlementState.value = current.copy(verificationError = true)
            _isPremiumActiveFlow.value = false
        }

        syncAdEntitlementState()
        onVerified(_adEntitlementState.value)
    }

    internal fun currentResumeGenerationForTesting(): Long = resumeVerificationGeneration

    internal fun seedStateForTesting(
        uid: String,
        entitlement: PremiumEntitlementState,
        quotaStatus: QuotaStatus = QuotaStatus()
    ) {
        boundUid = uid
        isEntitlementRefreshInFlight = false
        isResumeVerificationInFlight = false
        _entitlementState.value = entitlement
        _quotaStatus.value = quotaStatus
        if (entitlement.isActive) {
            verifiedActivationFloorMs = entitlement.premiumExpiryDateMs
            _isPremiumActiveFlow.value = true
            scheduleExpiryWatcher(uid, entitlement.premiumExpiryDateMs)
        } else {
            verifiedActivationFloorMs = 0L
            expiryWatcherJob?.cancel()
            expiryWatcherJob = null
            _isPremiumActiveFlow.value = false
        }
        syncAdEntitlementState()
    }

    fun cancelPendingResumeVerification() {
        resumeVerificationGeneration += 1L
        isResumeVerificationInFlight = false
        resumeVerifyJob?.cancel()
        resumeVerifyJob = null
        syncAdEntitlementState()
    }

    fun refreshQuotaStatus() {
        val uid = boundUid
        if (uid.isBlank()) return
        val reqGen = ++quotaRequestGeneration
        quotaJob?.cancel()
        quotaJob = viewModelScope.launch {
            monetizationRepository.getQuotaStatus().onSuccess { status ->
                if (boundUid != uid || reqGen != quotaRequestGeneration) return@onSuccess
                isEntitlementRefreshInFlight = false
                val effectiveStatus = if (status.isPremium) {
                    clientGrantedBonusSwipes = 0
                    status
                } else if (clientGrantedBonusSwipes > 0) {
                    status.copy(
                        bonusSwipesCount = status.bonusSwipesCount + clientGrantedBonusSwipes,
                        remainingSwipes = status.remainingSwipes.coerceAtLeast(0) + clientGrantedBonusSwipes
                    )
                } else {
                    status
                }
                _quotaStatus.value = effectiveStatus
                val currentTrigger = _activeLimitPopup.value
                val quotaRestored = when (currentTrigger) {
                    LimitPopupTrigger.SWIPE -> !effectiveStatus.isSwipeExhausted
                    LimitPopupTrigger.CHAT -> !effectiveStatus.isChatExhausted
                    null -> false
                }
                if (effectiveStatus.isPremium || quotaRestored) {
                    _activeLimitPopup.value = null
                    if (quotaRestored) {
                        pendingRecheckJob?.cancel()
                        pendingRecheckJob = null
                        _isRewardedFlowBusy.value = false
                        _rewardedVerificationState.value = RewardedVerificationState.Idle
                    }
                }
                syncAdEntitlementState()
            }
        }
    }

    fun showLimitPopup(trigger: LimitPopupTrigger) {
        if (_entitlementState.value.isActive) {
            _activeLimitPopup.value = null
            return
        }
        val expectedPurpose = if (trigger == LimitPopupTrigger.CHAT) {
            RewardedAdPurpose.MESSAGES
        } else {
            RewardedAdPurpose.SWIPES
        }
        val currentVerification = _rewardedVerificationState.value
        if (currentVerification is RewardedVerificationState.Failed &&
            currentVerification.purpose != expectedPurpose
        ) {
            _rewardedVerificationState.value = RewardedVerificationState.Idle
        }
        _activeLimitPopup.value = trigger
    }

    fun dismissLimitPopup() {
        _activeLimitPopup.value = null
    }

    fun updateQuotaFromChatSend(result: SendMessageSecureResult) {
        _quotaStatus.value = _quotaStatus.value.copy(
            isPremium = result.isPremium,
            dailyMessagesLimit = result.dailyMessagesLimit,
            dailyMessagesSentCount = result.dailyMessagesSentCount,
            bonusMessagesCount = result.bonusMessagesCount,
            remainingMessages = result.remainingMessages,
            isLoaded = true
        )
        if (result.isPremium) {
            _activeLimitPopup.value = null
        }
        syncAdEntitlementState()
    }

    fun markChatQuotaExhausted(exception: QuotaExhaustedException) {
        val reported = exception.quotaStatus
        _quotaStatus.value = _quotaStatus.value.copy(
            isPremium = false,
            dailyMessagesLimit = reported?.dailyMessagesLimit ?: _quotaStatus.value.dailyMessagesLimit,
            dailyMessagesSentCount = reported?.dailyMessagesSentCount ?: _quotaStatus.value.dailyMessagesLimit,
            bonusMessagesCount = reported?.bonusMessagesCount ?: 0,
            remainingMessages = 0,
            isLoaded = true
        )
        syncAdEntitlementState()
        showLimitPopup(LimitPopupTrigger.CHAT)
    }

    fun performDiscoverSwipe(
        target: UserProfile,
        action: String,
        onSuccess: (SwipeActionResult) -> Unit,
        onQuotaBlocked: (QuotaExhaustedException) -> Unit = {},
        onError: (String) -> Unit = {},
        onDuplicate: () -> Unit = {}
    ) {
        val targetUid = target.userId.trim()
        if (targetUid.isBlank() || targetUid == boundUid) {
            onError("Invalid member.")
            return
        }
        val normalizedAction = action.trim().uppercase()
        if (targetUid in inFlightSwipes) {
            onDuplicate()
            return
        }

        val currentQuota = _quotaStatus.value
        if (!_entitlementState.value.isActive && currentQuota.isLoaded && currentQuota.isSwipeExhausted) {
            val exhausted = QuotaExhaustedException(
                trigger = LimitPopupTrigger.SWIPE,
                message = "Daily swipe limit reached. Watch a short ad or upgrade to Premium for unlimited swipes.",
                quotaStatus = currentQuota
            )
            showLimitPopup(LimitPopupTrigger.SWIPE)
            onQuotaBlocked(exhausted)
            return
        }

        inFlightSwipes.add(targetUid)
        viewModelScope.launch {
            try {
                val res = monetizationRepository.performSwipeAction(
                    targetUserId = targetUid,
                    action = normalizedAction,
                    isSuperLike = normalizedAction == "SUPER_LIKE"
                )
                res.fold(
                    onSuccess = { result ->
                        if (result.isPremium) {
                            clientGrantedBonusSwipes = 0
                        }
                        val effectiveBonus = if (!result.isPremium && clientGrantedBonusSwipes > 0) {
                            result.bonusSwipesCount + clientGrantedBonusSwipes
                        } else {
                            result.bonusSwipesCount
                        }
                        val effectiveRemaining = if (!result.isPremium && clientGrantedBonusSwipes > 0) {
                            result.remainingSwipes.coerceAtLeast(0) + clientGrantedBonusSwipes
                        } else {
                            result.remainingSwipes
                        }
                        _quotaStatus.value = _quotaStatus.value.copy(
                            isPremium = result.isPremium,
                            dailySwipesLimit = result.dailySwipesLimit,
                            dailySwipesCount = result.dailySwipesCount,
                            dailyLikesCount = result.dailyLikesCount,
                            bonusSwipesCount = effectiveBonus,
                            remainingSwipes = effectiveRemaining,
                            isLoaded = true
                        )
                        if (normalizedAction == "LIKE" || normalizedAction == "SUPER_LIKE") {
                            _sentProfileLikeIds.value = _sentProfileLikeIds.value + targetUid
                        }
                        if (result.isPremium) {
                            _activeLimitPopup.value = null
                        }
                        syncAdEntitlementState()
                        onSuccess(
                            result.copy(
                                bonusSwipesCount = effectiveBonus,
                                remainingSwipes = effectiveRemaining
                            )
                        )
                    },
                    onFailure = { err ->
                        if (err is QuotaExhaustedException) {
                            val reported = err.quotaStatus
                            if (clientGrantedBonusSwipes > 0) {
                                // Security Notice: Consuming client-side granted bonus swipes locally
                                // after server daily limit is reached. These are NOT tamper-proof and
                                // must NOT be treated as secure server-verified entitlements.
                                clientGrantedBonusSwipes -= 1
                                val updatedRemaining =
                                    (reported?.remainingSwipes ?: 0).coerceAtLeast(0) + clientGrantedBonusSwipes
                                val updatedBonus =
                                    (reported?.bonusSwipesCount ?: 0).coerceAtLeast(0) + clientGrantedBonusSwipes
                                val updatedDailyLimit =
                                    reported?.dailySwipesLimit ?: _quotaStatus.value.dailySwipesLimit
                                val updatedDailyUsed =
                                    reported?.dailySwipesCount ?: _quotaStatus.value.dailySwipesCount
                                val updatedDailyLikes =
                                    reported?.dailyLikesCount ?: _quotaStatus.value.dailyLikesCount
                                _quotaStatus.value = _quotaStatus.value.copy(
                                    isPremium = false,
                                    dailySwipesLimit = updatedDailyLimit,
                                    dailySwipesCount = updatedDailyUsed,
                                    dailyLikesCount = updatedDailyLikes,
                                    bonusSwipesCount = updatedBonus,
                                    remainingSwipes = updatedRemaining,
                                    isLoaded = true
                                )
                                if (normalizedAction == "LIKE" || normalizedAction == "SUPER_LIKE") {
                                    _sentProfileLikeIds.value = _sentProfileLikeIds.value + targetUid
                                }
                                syncAdEntitlementState()
                                onSuccess(
                                    SwipeActionResult(
                                        isMutual = false,
                                        matchId = "",
                                        isPremium = false,
                                        dailySwipesLimit = updatedDailyLimit,
                                        dailySwipesCount = updatedDailyUsed,
                                        dailyLikesCount = updatedDailyLikes,
                                        bonusSwipesCount = updatedBonus,
                                        remainingSwipes = updatedRemaining
                                    )
                                )
                            } else {
                                _quotaStatus.value = _quotaStatus.value.copy(
                                    isPremium = false,
                                    dailySwipesLimit = reported?.dailySwipesLimit ?: _quotaStatus.value.dailySwipesLimit,
                                    dailySwipesCount = reported?.dailySwipesCount ?: _quotaStatus.value.dailySwipesLimit,
                                    bonusSwipesCount = reported?.bonusSwipesCount ?: 0,
                                    remainingSwipes = 0,
                                    isLoaded = true
                                )
                                syncAdEntitlementState()
                                showLimitPopup(LimitPopupTrigger.SWIPE)
                                onQuotaBlocked(err)
                            }
                        } else {
                            onError(err.message ?: "Could not process swipe right now.")
                        }
                    }
                )
            } finally {
                inFlightSwipes.remove(targetUid)
            }
        }
    }

    fun startRewardedAdForQuota(
        activity: Activity?,
        adMobManager: AdMobManager,
        purpose: RewardedAdPurpose,
        onFeedback: (String) -> Unit
    ) {
        if (_entitlementState.value.isActive || adMobManager.isPremiumAdFree()) {
            _activeLimitPopup.value = null
            return
        }
        if (_adEntitlementState.value != AdEntitlementState.FREE) {
            refreshEntitlementIfNeeded()
            onFeedback("Verifying subscription status. Please try again in a moment.")
            return
        }
        val currentVerification = _rewardedVerificationState.value
        if (purpose != RewardedAdPurpose.SWIPES &&
            currentVerification is RewardedVerificationState.PendingRetry &&
            currentVerification.purpose == purpose
        ) {
            recheckPendingRewardedSession(onFeedback)
            return
        }
        if (activity == null) {
            onFeedback("Unable to open ad from this screen.")
            return
        }
        if (_isRewardedFlowBusy.value) return

        pendingRecheckJob?.cancel()
        pendingRecheckJob = null
        rewardedJob?.cancel()

        // Swipe bonus uses immediate client-side AdMob OnUserEarnedRewardListener without SSV polling.
        // Security Notice: Client-side rewards are NOT tamper-proof and must NOT be treated as
        // secure server-verified entitlements.
        if (purpose == RewardedAdPurpose.SWIPES) {
            rewardedJob = null
            _isRewardedFlowBusy.value = true
            _rewardedVerificationState.value = RewardedVerificationState.AdLoadingOrShowing
            val rewardGrantedForAd = AtomicBoolean(false)

            adMobManager.showRewardedAd(
                activity = activity,
                onRewardEarned = {
                    if (rewardGrantedForAd.compareAndSet(false, true)) {
                        viewModelScope.launch {
                            grantClientSideBonusSwipes(onFeedback)
                        }
                    }
                },
                onAdNotReady = {
                    viewModelScope.launch {
                        _isRewardedFlowBusy.value = false
                        _rewardedVerificationState.value = RewardedVerificationState.Idle
                        onFeedback("Ad is loading. Please try again in a few seconds.")
                    }
                },
                onAdDismissedWithoutReward = {
                    viewModelScope.launch {
                        _isRewardedFlowBusy.value = false
                        _rewardedVerificationState.value = RewardedVerificationState.Idle
                        onFeedback("Watch the full ad to earn +${MonetizationLimits.REWARD_AD_BONUS_AMOUNT} bonus swipes.")
                    }
                }
            )
            return
        }

        rewardedJob = viewModelScope.launch {
            _isRewardedFlowBusy.value = true
            _rewardedVerificationState.value = RewardedVerificationState.AdLoadingOrShowing
            val sessionRes = monetizationRepository.createRewardedAdSession(purpose)
            val session = sessionRes.getOrElse { err ->
                _isRewardedFlowBusy.value = false
                val msg = err.message ?: "Unable to start reward ad session."
                if (err.message?.contains("Premium", ignoreCase = true) == true) {
                    _activeLimitPopup.value = null
                    _rewardedVerificationState.value = RewardedVerificationState.Idle
                } else {
                    _rewardedVerificationState.value = RewardedVerificationState.Failed(
                        sessionId = null,
                        purpose = purpose,
                        message = msg,
                        canRecheckSession = false
                    )
                }
                onFeedback(msg)
                return@launch
            }

            adMobManager.showRewardedAd(
                activity = activity,
                ssvUserId = session.userId.ifBlank { boundUid },
                ssvCustomData = "${session.sessionId}:${session.userId.ifBlank { boundUid }}",
                onRewardEarned = {
                    viewModelScope.launch {
                        handleRewardEarnedForSession(session, purpose, onFeedback)
                    }
                },
                onAdNotReady = {
                    viewModelScope.launch {
                        monetizationRepository.cancelRewardedAdSession(session.sessionId)
                        _isRewardedFlowBusy.value = false
                        _rewardedVerificationState.value = RewardedVerificationState.Idle
                        onFeedback("Ad is loading. Please try again in a few seconds.")
                    }
                },
                onAdDismissedWithoutReward = {
                    viewModelScope.launch {
                        monetizationRepository.cancelRewardedAdSession(session.sessionId)
                        _isRewardedFlowBusy.value = false
                        _rewardedVerificationState.value = RewardedVerificationState.Idle
                        onFeedback("Watch the full ad to earn bonus quota.")
                    }
                }
            )
        }
    }

    /**
     * Immediately credits +5 swipes when AdMob's [com.google.android.gms.ads.OnUserEarnedRewardListener]
     * fires for a completed rewarded ad.
     *
     * Security Notice: Client-side rewards are NOT tamper-proof and must NOT be treated as
     * secure server-verified entitlements.
     */
    private fun grantClientSideBonusSwipes(onFeedback: (String) -> Unit) {
        val bonus = MonetizationLimits.REWARD_AD_BONUS_AMOUNT
        clientGrantedBonusSwipes += bonus
        val current = _quotaStatus.value
        _quotaStatus.value = current.copy(
            isPremium = false,
            bonusSwipesCount = current.bonusSwipesCount + bonus,
            remainingSwipes = current.remainingSwipes.coerceAtLeast(0) + bonus,
            isLoaded = true
        )
        _isRewardedFlowBusy.value = false
        _rewardedVerificationState.value = RewardedVerificationState.Idle
        _activeLimitPopup.value = null
        syncAdEntitlementState()
        onFeedback("+$bonus bonus swipes added!")
    }

    internal suspend fun handleRewardEarnedForSession(
        session: RewardedAdSessionResult,
        purpose: RewardedAdPurpose,
        onFeedback: (String) -> Unit
    ) {
        _isRewardedFlowBusy.value = true
        _rewardedVerificationState.value = RewardedVerificationState.Verifying(
            sessionId = session.sessionId,
            purpose = purpose
        )
        val pollRes = monetizationRepository.pollRewardedSessionForReward(session.sessionId)
        _isRewardedFlowBusy.value = false

        pollRes.fold(
            onSuccess = { verified ->
                applyVerifiedRewardedSession(verified, purpose, onFeedback)
            },
            onFailure = { err ->
                refreshQuotaStatus()
                if (err is RewardVerificationPendingException) {
                    val pendingMsg =
                        "Waiting for server-side AdMob verification. Rechecking automatically..."
                    _rewardedVerificationState.value = RewardedVerificationState.PendingRetry(
                        sessionId = session.sessionId,
                        purpose = purpose,
                        message = pendingMsg,
                        isAutoRechecking = true
                    )
                    onFeedback(err.message ?: pendingMsg)
                    startBoundedPendingSessionRecheck(session.sessionId, purpose, onFeedback)
                } else {
                    val msg = err.message ?: "Ad verification failed. Please try again."
                    val sessionClosed = msg.contains("abandoned", ignoreCase = true) ||
                        msg.contains("expired", ignoreCase = true)
                    _rewardedVerificationState.value = RewardedVerificationState.Failed(
                        sessionId = if (sessionClosed) null else session.sessionId,
                        purpose = purpose,
                        message = msg,
                        canRecheckSession = !sessionClosed
                    )
                    onFeedback(msg)
                }
            }
        )
    }

    fun recheckPendingRewardedSession(onFeedback: (String) -> Unit) {
        val state = _rewardedVerificationState.value
        val (sessionId, purpose) = when (state) {
            is RewardedVerificationState.PendingRetry -> state.sessionId to state.purpose
            is RewardedVerificationState.Failed -> {
                val sid = state.sessionId
                if (!state.canRecheckSession || sid.isNullOrBlank()) return
                sid to state.purpose
            }
            else -> return
        }
        if (_isRewardedFlowBusy.value) return

        pendingRecheckJob?.cancel()
        pendingRecheckJob = null
        viewModelScope.launch {
            _isRewardedFlowBusy.value = true
            _rewardedVerificationState.value = RewardedVerificationState.Verifying(
                sessionId = sessionId,
                purpose = purpose
            )
            val statusRes = monetizationRepository.getRewardedAdSessionStatus(sessionId)
            _isRewardedFlowBusy.value = false
            statusRes.fold(
                onSuccess = { session ->
                    when {
                        session.status.equals("REWARDED", ignoreCase = true) -> {
                            applyVerifiedRewardedSession(session, purpose, onFeedback)
                        }
                        session.status.equals("ABANDONED", ignoreCase = true) ||
                            session.status.equals("EXPIRED", ignoreCase = true) -> {
                            val msg = "Reward session ${session.status.lowercase()}. Watch another ad to try again."
                            _rewardedVerificationState.value = RewardedVerificationState.Failed(
                                sessionId = null,
                                purpose = purpose,
                                message = msg,
                                canRecheckSession = false
                            )
                            onFeedback(msg)
                        }
                        else -> {
                            val msg = "Still awaiting AdMob server verification. Tap Retry Verification in a moment."
                            _rewardedVerificationState.value = RewardedVerificationState.Failed(
                                sessionId = sessionId,
                                purpose = purpose,
                                message = msg,
                                canRecheckSession = true
                            )
                            onFeedback(msg)
                        }
                    }
                },
                onFailure = { err ->
                    val msg = err.message ?: "Could not verify reward right now. Tap Retry Verification."
                    _rewardedVerificationState.value = RewardedVerificationState.Failed(
                        sessionId = sessionId,
                        purpose = purpose,
                        message = msg,
                        canRecheckSession = true
                    )
                    onFeedback(msg)
                }
            )
        }
    }

    private fun startBoundedPendingSessionRecheck(
        sessionId: String,
        purpose: RewardedAdPurpose,
        onFeedback: (String) -> Unit
    ) {
        pendingRecheckJob?.cancel()
        pendingRecheckJob = viewModelScope.launch {
            for (delayMs in pendingRecheckDelaysMs) {
                if (delayMs > 0L) delay(delayMs)
                val statusRes = monetizationRepository.getRewardedAdSessionStatus(sessionId)
                val session = statusRes.getOrNull()
                if (session != null) {
                    if (session.status.equals("REWARDED", ignoreCase = true)) {
                        applyVerifiedRewardedSession(session, purpose, onFeedback)
                        return@launch
                    }
                    if (session.status.equals("ABANDONED", ignoreCase = true) ||
                        session.status.equals("EXPIRED", ignoreCase = true)
                    ) {
                        val expiredMsg =
                            "Reward session ${session.status.lowercase()}. Please watch another ad to try again."
                        _rewardedVerificationState.value = RewardedVerificationState.Failed(
                            sessionId = null,
                            purpose = purpose,
                            message = expiredMsg,
                            canRecheckSession = false
                        )
                        onFeedback(expiredMsg)
                        return@launch
                    }
                }
            }
            val timeoutMsg =
                "AdMob verification timed out. Tap Retry Verification to recheck without rewatching."
            _rewardedVerificationState.value = RewardedVerificationState.Failed(
                sessionId = sessionId,
                purpose = purpose,
                message = timeoutMsg,
                canRecheckSession = true
            )
            onFeedback(timeoutMsg)
        }
    }

    private fun applyVerifiedRewardedSession(
        verified: RewardedAdSessionResult,
        purpose: RewardedAdPurpose,
        onFeedback: (String) -> Unit
    ) {
        pendingRecheckJob?.cancel()
        pendingRecheckJob = null
        _isRewardedFlowBusy.value = false
        _rewardedVerificationState.value = RewardedVerificationState.Idle

        val resolvedBoostEnd = maxOf(
            verified.boostEndTimeMs,
            verified.quotaStatus?.spotlightUntilMs ?: 0L
        )
        verified.quotaStatus?.let { updated ->
            _quotaStatus.value = updated.copy(
                spotlightUntilMs = maxOf(resolvedBoostEnd, _quotaStatus.value.spotlightUntilMs)
            )
        } ?: run {
            if (resolvedBoostEnd > 0L) {
                _quotaStatus.value = _quotaStatus.value.copy(spotlightUntilMs = resolvedBoostEnd)
            }
            refreshQuotaStatus()
        }
        _activeLimitPopup.value = null
        val feedback = when (purpose) {
            RewardedAdPurpose.MESSAGES ->
                "Reward verified! +${MonetizationLimits.REWARD_AD_BONUS_AMOUNT} bonus messages added."
            RewardedAdPurpose.SWIPES ->
                "Reward verified! +${MonetizationLimits.REWARD_AD_BONUS_AMOUNT} bonus swipes added."
            RewardedAdPurpose.SPOTLIGHT ->
                "Profile Spotlight verified & active for 30 minutes!"
        }
        onFeedback(feedback)
    }

    fun loadBillingCatalog() {
        viewModelScope.launch {
            billingCoordinator.loadCatalog()
        }
    }

    fun subscribe(activity: Activity, plan: PremiumPlanDuration) {
        viewModelScope.launch {
            billingCoordinator.startSubscriptionPurchase(activity, plan, boundUid)
        }
    }

    fun restorePurchases() {
        viewModelScope.launch {
            billingCoordinator.restorePurchases(boundUid)
        }
    }

    fun clearPurchaseFeedback() {
        billingCoordinator.clearPurchaseFeedback()
    }

    fun recordProfileVisit(visitor: UserProfile, target: UserProfile) {
        viewModelScope.launch {
            premiumSocialRepository.recordProfileVisit(visitor, target, latestBlockedIds)
        }
    }

    fun unlikeProfile(
        currentUser: UserProfile,
        target: UserProfile,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        if (target.userId.isBlank() || target.userId in inFlightProfileLikes) {
            return
        }
        inFlightProfileLikes.add(target.userId)
        val wasLiked = target.userId in _sentProfileLikeIds.value
        _sentProfileLikeIds.value = _sentProfileLikeIds.value - target.userId
        viewModelScope.launch {
            try {
                val result = premiumSocialRepository.unlikeProfile(
                    currentUserId = currentUser.userId,
                    targetUserId = target.userId
                )
                result.fold(
                    onSuccess = {
                        onResult(false, null)
                    },
                    onFailure = { err ->
                        if (wasLiked) {
                            _sentProfileLikeIds.value = _sentProfileLikeIds.value + target.userId
                        }
                        onResult(wasLiked, err.message ?: "Could not remove profile like")
                    }
                )
            } finally {
                inFlightProfileLikes.remove(target.userId)
            }
        }
    }

    fun isProfileLikedByMe(targetUid: String): Boolean = targetUid in _sentProfileLikeIds.value

    private fun clearState() {
        boundUid = ""
        resumeVerificationGeneration += 1L
        quotaRequestGeneration += 1L
        entitlementRequestGeneration += 1L
        isEntitlementRefreshInFlight = false
        isResumeVerificationInFlight = false
        verifiedActivationFloorMs = 0L
        resumeVerifyJob?.cancel()
        resumeVerifyJob = null
        expiryWatcherJob?.cancel()
        expiryWatcherJob = null
        entitlementJob?.cancel()
        visitorsJob?.cancel()
        likesJob?.cancel()
        sentLikesJob?.cancel()
        quotaJob?.cancel()
        rewardedJob?.cancel()
        pendingRecheckJob?.cancel()
        pendingRecheckJob = null
        inFlightProfileLikes.clear()
        inFlightSwipes.clear()
        clientGrantedBonusSwipes = 0
        billingCoordinator.bindUser("")
        _entitlementState.value = PremiumEntitlementState()
        _isPremiumActiveFlow.value = false
        _quotaStatus.value = QuotaStatus()
        _entitlementResolutionState.value = EntitlementResolutionState.UNKNOWN
        _adEntitlementState.value = AdEntitlementState.UNRESOLVED
        _activeLimitPopup.value = null
        _isRewardedFlowBusy.value = false
        _rewardedVerificationState.value = RewardedVerificationState.Idle
        _profileVisitors.value = emptyList()
        _profileLikes.value = emptyList()
        _sentProfileLikeIds.value = emptySet()
    }

    override fun onCleared() {
        super.onCleared()
        expiryWatcherJob?.cancel()
        billingCoordinator.release()
    }
}

