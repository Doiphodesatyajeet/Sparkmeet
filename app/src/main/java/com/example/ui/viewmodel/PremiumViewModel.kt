package com.example.ui.viewmodel

import android.app.Activity
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.billing.PlayBillingClientBackend
import com.example.billing.PlayBillingCoordinator
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumPlanOption
import com.example.data.model.ProfileLike
import com.example.data.model.ProfileVisitor
import com.example.data.model.PurchaseFlowState
import com.example.data.model.UserProfile
import com.example.data.repository.CloudflareWorkerSubscriptionVerifier
import com.example.data.repository.PremiumRepository
import com.example.data.repository.PremiumSocialRepository
import com.example.data.repository.ServerAwareBillingGateway
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

class PremiumViewModel(application: Application) : AndroidViewModel(application) {

    private val premiumRepository = PremiumRepository()
    private val premiumSocialRepository = PremiumSocialRepository()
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

    private val _entitlementState = MutableStateFlow(PremiumEntitlementState())
    val entitlementState: StateFlow<PremiumEntitlementState> = _entitlementState.asStateFlow()

    private val _profileVisitors = MutableStateFlow<List<ProfileVisitor>>(emptyList())
    val profileVisitors: StateFlow<List<ProfileVisitor>> = _profileVisitors.asStateFlow()

    private val _profileLikes = MutableStateFlow<List<ProfileLike>>(emptyList())
    val profileLikes: StateFlow<List<ProfileLike>> = _profileLikes.asStateFlow()

    private val _sentProfileLikeIds = MutableStateFlow<Set<String>>(emptySet())
    val sentProfileLikeIds: StateFlow<Set<String>> = _sentProfileLikeIds.asStateFlow()

    private var latestBlockedIds: Set<String> = emptySet()

    private val billingCoordinator = PlayBillingCoordinator(
        packageName = application.packageName,
        gateway = billingBackend,
        verifier = verifier,
        scope = viewModelScope,
        onEntitlementUpdated = {
            if (boundUid.isNotBlank()) {
                _entitlementState.value = premiumRepository.refreshPremiumEntitlement(boundUid)
            }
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
        billingCoordinator.bindUser(uid)

        entitlementJob?.cancel()
        entitlementJob = viewModelScope.launch {
            premiumRepository.observePremiumEntitlement(uid).collect { state ->
                _entitlementState.value = state
            }
        }

        sentLikesJob?.cancel()
        sentLikesJob = viewModelScope.launch {
            premiumSocialRepository.observeSentProfileLikeIds(uid).collect { ids ->
                _sentProfileLikeIds.value = ids
            }
        }

        visitorsJob?.cancel()
        visitorsJob = viewModelScope.launch {
            combine(_entitlementState, blockedIdsFlow) { ent, blocked ->
                latestBlockedIds = blocked
                ent.isActive to blocked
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
            combine(_entitlementState, blockedIdsFlow) { ent, blocked ->
                latestBlockedIds = blocked
                ent.isActive to blocked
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

    fun toggleProfileLike(
        currentUser: UserProfile,
        target: UserProfile,
        onResult: (Boolean, String?) -> Unit = { _, _ -> }
    ) {
        val currentlyLiked = target.userId in _sentProfileLikeIds.value
        _sentProfileLikeIds.value = if (currentlyLiked) {
            _sentProfileLikeIds.value - target.userId
        } else {
            _sentProfileLikeIds.value + target.userId
        }
        viewModelScope.launch {
            val result = premiumSocialRepository.toggleProfileLike(
                currentUser = currentUser,
                target = target,
                currentlyLiked = currentlyLiked,
                blockedIds = latestBlockedIds
            )
            result.fold(
                onSuccess = { nowLiked ->
                    onResult(nowLiked, null)
                },
                onFailure = { err ->
                    // Roll back optimistic state on Firestore denial
                    _sentProfileLikeIds.value = if (currentlyLiked) {
                        _sentProfileLikeIds.value + target.userId
                    } else {
                        _sentProfileLikeIds.value - target.userId
                    }
                    onResult(currentlyLiked, err.message ?: "Could not update profile like")
                }
            )
        }
    }

    fun isProfileLikedByMe(targetUid: String): Boolean = targetUid in _sentProfileLikeIds.value

    private fun clearState() {
        boundUid = ""
        entitlementJob?.cancel()
        visitorsJob?.cancel()
        likesJob?.cancel()
        sentLikesJob?.cancel()
        billingCoordinator.bindUser("")
        _entitlementState.value = PremiumEntitlementState()
        _profileVisitors.value = emptyList()
        _profileLikes.value = emptyList()
        _sentProfileLikeIds.value = emptySet()
    }

    override fun onCleared() {
        super.onCleared()
        billingCoordinator.release()
    }
}
