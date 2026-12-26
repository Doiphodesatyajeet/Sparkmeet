package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.data.model.UserProfile
import com.example.ui.components.DiscoverSwipeAction
import com.example.ui.components.SparkMeetDialogTitle
import kotlinx.coroutines.launch
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ads.AdEntitlementStatus
import com.example.ads.AdMobManager
import com.example.data.model.AdEntitlementState
import com.example.data.model.AppNotification
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.PremiumCustomizationResolver
import com.example.data.model.PurchaseFlowState
import com.example.data.model.RewardedAdPurpose
import com.example.data.preferences.ThemeMode
import com.example.service.NotificationPermissionCoordinator
import com.example.service.SparkActiveSessionManager
import com.example.service.SparkNotificationHelper
import com.example.ui.components.PremiumUpgradePopup
import com.example.ui.components.SparkBottomBar
import com.example.ui.navigation.SparkRouteGuard
import com.example.ui.navigation.SparkRoutes
import com.example.ui.screens.*
import com.example.ui.theme.SparkMeetTheme
import com.example.ui.viewmodel.AppSessionViewModel
import com.example.ui.viewmodel.MessagingViewModel
import com.example.ui.viewmodel.PremiumViewModel
import com.example.ui.viewmodel.SocialHubViewModel
import com.example.update.InAppUpdateManager

class MainActivity : ComponentActivity() {

    private val sessionViewModel: AppSessionViewModel by viewModels()
    private val socialViewModel: SocialHubViewModel by viewModels()
    private val messagingViewModel: MessagingViewModel by viewModels()
    private val premiumViewModel: PremiumViewModel by viewModels()
    private lateinit var inAppUpdateManager: InAppUpdateManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        SparkNotificationHelper.createNotificationChannels(this)
        inAppUpdateManager = InAppUpdateManager(this)
        inAppUpdateManager.checkForAppUpdate()
        handleNotificationIntent(intent)

        setContent {
            val themeMode by sessionViewModel.themeMode.collectAsStateWithLifecycle()
            val isAuthenticated by sessionViewModel.isAuthenticated.collectAsStateWithLifecycle()
            val isAuthCheckCompleted by sessionViewModel.isAuthCheckCompleted.collectAsStateWithLifecycle()
            val isAuthLoading by sessionViewModel.isAuthLoading.collectAsStateWithLifecycle()
            val isProfileSaving by sessionViewModel.isProfileSaving.collectAsStateWithLifecycle()
            val currentUser by sessionViewModel.currentUser.collectAsStateWithLifecycle()
            val onboardingSeen by sessionViewModel.onboardingSeen.collectAsStateWithLifecycle()
            val soundEnabled by sessionViewModel.soundEnabled.collectAsStateWithLifecycle()
            val devNoticeState by sessionViewModel.devNoticeState.collectAsStateWithLifecycle()
            val notifications by sessionViewModel.notifications.collectAsStateWithLifecycle()
            val currentUserPresence by sessionViewModel.currentUserPresence.collectAsStateWithLifecycle()
            val notificationPermissionPrompted by sessionViewModel.notificationPermissionPrompted.collectAsStateWithLifecycle()
            val feedbackMessage by sessionViewModel.feedbackMessage.collectAsStateWithLifecycle()
            val feedbackSubmissionState by sessionViewModel.feedbackSubmissionState.collectAsStateWithLifecycle()
            val pendingDeepLink by sessionViewModel.pendingDeepLink.collectAsStateWithLifecycle()
            val isUpdateDownloaded by inAppUpdateManager.isUpdateDownloaded.collectAsStateWithLifecycle()

            val discoverUsers by socialViewModel.discoverUsers.collectAsStateWithLifecycle()
            val searchResults by socialViewModel.searchResults.collectAsStateWithLifecycle()
            val isSearchingUsers by socialViewModel.isSearchingUsers.collectAsStateWithLifecycle()
            val dismissedDiscoverIds by socialViewModel.dismissedDiscoverIds.collectAsStateWithLifecycle()
            val searchQuery by socialViewModel.searchQuery.collectAsStateWithLifecycle()
            val selectedInterest by socialViewModel.selectedInterestFilter.collectAsStateWithLifecycle()
            val incomingRequests by socialViewModel.incomingRequests.collectAsStateWithLifecycle()
            val sentRequests by socialViewModel.sentRequests.collectAsStateWithLifecycle()
            val friendProfiles by socialViewModel.friendProfiles.collectAsStateWithLifecycle()
            val blockedProfiles by socialViewModel.blockedProfiles.collectAsStateWithLifecycle()

            val conversations by messagingViewModel.conversations.collectAsStateWithLifecycle()
            val unreadMessagesCount by messagingViewModel.unreadTotal.collectAsStateWithLifecycle()
            val activePartner by messagingViewModel.activePartner.collectAsStateWithLifecycle()
            val activePartnerPresence by messagingViewModel.activePartnerPresence.collectAsStateWithLifecycle()
            val activeMessages by messagingViewModel.activeMessages.collectAsStateWithLifecycle()
            val isPartnerTyping by messagingViewModel.isPartnerTyping.collectAsStateWithLifecycle()
            val isSendingMedia by messagingViewModel.isSendingMedia.collectAsStateWithLifecycle()
            val isSendingText by messagingViewModel.isSendingText.collectAsStateWithLifecycle()
            val chatAccessDenied by messagingViewModel.chatAccessDenied.collectAsStateWithLifecycle()
            val coroutineScope = rememberCoroutineScope()

            val premiumEntitlement by premiumViewModel.entitlementState.collectAsStateWithLifecycle()
            val entitlementResolutionState by premiumViewModel.entitlementResolutionState.collectAsStateWithLifecycle()
            val adEntitlementState by premiumViewModel.adEntitlementState.collectAsStateWithLifecycle()
            val premiumPlans by premiumViewModel.planOptions.collectAsStateWithLifecycle()
            val purchaseFlowState by premiumViewModel.purchaseState.collectAsStateWithLifecycle()
            val quotaStatus by premiumViewModel.quotaStatus.collectAsStateWithLifecycle()
            val activeLimitPopup by premiumViewModel.activeLimitPopup.collectAsStateWithLifecycle()
            val isRewardedFlowBusy by premiumViewModel.isRewardedFlowBusy.collectAsStateWithLifecycle()
            val rewardedVerificationState by premiumViewModel.rewardedVerificationState.collectAsStateWithLifecycle()
            val profileVisitors by premiumViewModel.profileVisitors.collectAsStateWithLifecycle()
            val profileLikes by premiumViewModel.profileLikes.collectAsStateWithLifecycle()
            val sentProfileLikeIds by premiumViewModel.sentProfileLikeIds.collectAsStateWithLifecycle()
            val selectedPremiumTheme by sessionViewModel.premiumThemeStyle.collectAsStateWithLifecycle()
            val selectedAvatarFrame by sessionViewModel.premiumAvatarFrame.collectAsStateWithLifecycle()
            val selectedProfileDecoration by sessionViewModel.premiumProfileDecoration.collectAsStateWithLifecycle()
            val isEffectivePremium by premiumViewModel.isPremiumActiveFlow.collectAsStateWithLifecycle()
            val isEntitlementLoading =
                entitlementResolutionState == com.example.data.model.EntitlementResolutionState.UNKNOWN ||
                    entitlementResolutionState == com.example.data.model.EntitlementResolutionState.LOADING
            val canShowAds = isAuthenticated &&
                entitlementResolutionState == com.example.data.model.EntitlementResolutionState.RESOLVED_FREE &&
                adEntitlementState == AdEntitlementState.FREE
            val resolvedAdMobStatus = when {
                !isAuthenticated -> AdEntitlementStatus.UNRESOLVED
                entitlementResolutionState == com.example.data.model.EntitlementResolutionState.RESOLVED_PREMIUM ->
                    AdEntitlementStatus.PREMIUM
                entitlementResolutionState == com.example.data.model.EntitlementResolutionState.RESOLVED_FREE ->
                    AdEntitlementStatus.FREE
                else -> AdEntitlementStatus.UNRESOLVED
            }
            val effectiveCustomization = PremiumCustomizationResolver.resolve(
                selectedTheme = selectedPremiumTheme,
                selectedFrame = selectedAvatarFrame,
                selectedDecoration = selectedProfileDecoration,
                isPremiumActive = isEffectivePremium
            )
            val effectiveSpotlightUntilMs = maxOf(quotaStatus.spotlightUntilMs, currentUser.spotlightUntil)
            val adMobManager = remember(applicationContext) { AdMobManager.getInstance(applicationContext) }

            val navController = rememberNavController()
            val backStackEntry by navController.currentBackStackEntryAsState()
            val currentRoute = backStackEntry?.destination?.route

            val useDarkTheme = when (themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
            }

            LaunchedEffect(isAuthenticated, currentUser.userId) {
                val uid = if (isAuthenticated) currentUser.userId else ""
                socialViewModel.bindUser(uid)
                messagingViewModel.bindUser(uid)
                premiumViewModel.bindUser(uid, socialViewModel.blockedIds)
            }

            LaunchedEffect(currentUser.interestedIn) {
                socialViewModel.updateViewerPreference(currentUser.interestedIn)
            }

            LaunchedEffect(isAuthenticated, resolvedAdMobStatus, currentUser.isFullyCompleted) {
                adMobManager.updateEntitlementStatus(resolvedAdMobStatus)
                if (isAuthenticated && resolvedAdMobStatus == AdEntitlementStatus.FREE && currentUser.isFullyCompleted) {
                    adMobManager.preloadSecondaryRewardedAd()
                }
            }

            LaunchedEffect(feedbackMessage) {
                feedbackMessage?.let { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    sessionViewModel.clearMessage()
                }
            }

            var showNotificationRationaleDialog by remember { mutableStateOf(false) }

            val postNotificationsLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { granted ->
                sessionViewModel.markNotificationPermissionPrompted()
                if (granted) {
                    sessionViewModel.syncFcmTokenNow()
                }
            }

            // Redirect cleanly if user signs out or deletes account while on protected route
            LaunchedEffect(isAuthCheckCompleted, isAuthenticated, currentRoute) {
                if (isAuthCheckCompleted && !isAuthenticated &&
                    currentRoute != null && currentRoute !in SparkRoutes.preOnboardingRoutes
                ) {
                    navController.navigate(SparkRoutes.AUTH) {
                        popUpTo(0) { inclusive = true }
                    }
                }
            }

            // Prompt Android 13+ POST_NOTIFICATIONS contextually (Matches/Messages/Chat or match activity)
            val hasContextualNotificationEngagement = friendProfiles.isNotEmpty() ||
                incomingRequests.isNotEmpty() ||
                sentRequests.isNotEmpty() ||
                conversations.isNotEmpty()

            LaunchedEffect(
                isAuthCheckCompleted,
                isAuthenticated,
                currentUser.isFullyCompleted,
                currentRoute,
                notificationPermissionPrompted,
                hasContextualNotificationEngagement
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
                val isPermissionGranted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED

                if (isAuthenticated && isPermissionGranted && notificationPermissionPrompted == false) {
                    sessionViewModel.markNotificationPermissionPrompted()
                }

                if (NotificationPermissionCoordinator.shouldShowNotificationRationale(
                        sdkInt = Build.VERSION.SDK_INT,
                        isAuthenticated = isAuthenticated,
                        isAuthCheckCompleted = isAuthCheckCompleted,
                        isProfileCompleted = currentUser.isFullyCompleted,
                        currentRoute = currentRoute,
                        isPermissionGranted = isPermissionGranted,
                        hasAlreadyPrompted = notificationPermissionPrompted,
                        hasContextualEngagement = hasContextualNotificationEngagement
                    )
                ) {
                    showNotificationRationaleDialog = true
                }
            }

            fun navigateToTab(route: String) {
                navController.navigate(route) {
                    popUpTo(navController.graph.findStartDestination().id) {
                        saveState = true
                    }
                    launchSingleTop = true
                    restoreState = true
                }
            }

            fun openChatSafely(targetUid: String) {
                if (targetUid.isBlank()) {
                    navigateToTab(SparkRoutes.MESSAGES)
                    return
                }
                if (socialViewModel.isConnectedWith(targetUid)) {
                    navController.navigate(SparkRoutes.chatDetail(targetUid)) {
                        launchSingleTop = true
                    }
                    return
                }
                coroutineScope.launch {
                    val myUid = currentUser.userId
                    val isAuthorized = socialViewModel.hasMutualConnection(myUid, targetUid)
                    if (isAuthorized) {
                        navController.navigate(SparkRoutes.chatDetail(targetUid)) {
                            launchSingleTop = true
                        }
                    } else {
                        sessionViewModel.showMessage("Connect and accept a request first to chat.")
                        navigateToTab(SparkRoutes.CONNECTIONS)
                    }
                }
            }

            fun handleSuperLike(
                target: UserProfile,
                commitGate: kotlinx.coroutines.Deferred<Unit>? = null,
                recordOutcomeOnSuccess: Boolean = false,
                onResult: (Boolean) -> Unit = {}
            ) {
                if (target.userId.isBlank() || target.userId == currentUser.userId) {
                    onResult(false)
                    return
                }
                if (socialViewModel.isConnectedWith(target.userId)) {
                    openChatSafely(target.userId)
                    onResult(false)
                    return
                }
                if (socialViewModel.hasSentRequestTo(target.userId)) {
                    sessionViewModel.showMessage("Match request already pending for ${target.displayName}.")
                    onResult(false)
                    return
                }
                premiumViewModel.performDiscoverSwipe(
                    target = target,
                    action = "SUPER_LIKE",
                    onSuccess = { res ->
                        when {
                            res.alreadyConnected -> {
                                openChatSafely(target.userId)
                                onResult(false)
                            }
                            res.alreadyPending -> {
                                sessionViewModel.showMessage("Match request already pending for ${target.displayName}.")
                                if (recordOutcomeOnSuccess) {
                                    socialViewModel.recordSwipeOutcome(target.userId, isPass = false, commitGate = commitGate)
                                }
                                onResult(true)
                            }
                            res.isMutual -> {
                                sessionViewModel.showMessage("It's a Match with ${target.displayName}!")
                                if (recordOutcomeOnSuccess) {
                                    socialViewModel.recordSwipeOutcome(target.userId, isPass = false, commitGate = commitGate)
                                }
                                onResult(true)
                            }
                            else -> {
                                sessionViewModel.showMessage("Super Like sent to ${target.displayName}!")
                                if (recordOutcomeOnSuccess) {
                                    socialViewModel.recordSwipeOutcome(target.userId, isPass = false, commitGate = commitGate)
                                }
                                onResult(true)
                            }
                        }
                    },
                    onQuotaBlocked = { onResult(false) },
                    onError = { err ->
                        sessionViewModel.showMessage(err)
                        onResult(false)
                    },
                    onDuplicate = { onResult(false) }
                )
            }

            LaunchedEffect(chatAccessDenied, currentRoute) {
                if (chatAccessDenied && currentRoute == SparkRoutes.CHAT_DETAIL) {
                    messagingViewModel.clearChatAccessDenied()
                    messagingViewModel.closeChat(currentUser.userId)
                    sessionViewModel.showMessage("Connect and accept a request first to chat.")
                    if (!navController.popBackStack()) {
                        navigateToTab(SparkRoutes.CONNECTIONS)
                    }
                }
            }

            // Deep link navigation when authenticated & setup complete
            LaunchedEffect(pendingDeepLink, isAuthCheckCompleted, isAuthenticated, currentUser.isFullyCompleted) {
                val link = pendingDeepLink
                if (link != null && isAuthCheckCompleted && isAuthenticated && currentUser.isFullyCompleted) {
                    val (screen, targetUid) = link
                    when (screen) {
                        "chat" -> if (targetUid.isNotBlank()) {
                            openChatSafely(targetUid)
                        } else {
                            navigateToTab(SparkRoutes.MESSAGES)
                        }
                        "connections" -> navigateToTab(SparkRoutes.CONNECTIONS)
                        "notifications" -> navigateToTab(SparkRoutes.NOTIFICATIONS)
                        else -> navigateToTab(SparkRoutes.DISCOVER)
                    }
                    sessionViewModel.consumeDeepLink()
                }
            }

            val showBottomBar = currentRoute in SparkRoutes.bottomTabRoutes
            val unreadNotificationsCount = notifications.count { !it.isRead }

            SparkMeetTheme(
                darkTheme = useDarkTheme,
                premiumThemeStyle = effectiveCustomization.themeStyle,
                isPremiumActive = isEffectivePremium
            ) {
                Scaffold(
                    containerColor = MaterialTheme.colorScheme.background,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    bottomBar = {
                        if (showBottomBar) {
                            SparkBottomBar(
                                currentRoute = currentRoute,
                                pendingRequestsCount = incomingRequests.size,
                                unreadMessagesCount = unreadMessagesCount,
                                onNavigateTab = { navigateToTab(it) }
                            )
                        }
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding)
                    ) {
                        NavHost(
                            navController = navController,
                            startDestination = SparkRoutes.SPLASH
                        ) {
                            composable(SparkRoutes.SPLASH) {
                                SplashScreen(
                                    isAuthCheckCompleted = isAuthCheckCompleted,
                                    onContinue = {
                                        val next = when {
                                            isAuthenticated -> SparkRouteGuard.resolvePostAuthRoute(currentUser)
                                            onboardingSeen -> SparkRoutes.AUTH
                                            else -> SparkRoutes.ONBOARDING
                                        }
                                        navController.navigate(next) {
                                            popUpTo(SparkRoutes.SPLASH) { inclusive = true }
                                        }
                                    }
                                )
                            }

                            composable(SparkRoutes.ONBOARDING) {
                                OnboardingScreen(
                                    onFinished = {
                                        sessionViewModel.markOnboardingSeen()
                                        navController.navigate(SparkRoutes.AUTH) {
                                            popUpTo(SparkRoutes.ONBOARDING) { inclusive = true }
                                        }
                                    }
                                )
                            }

                            composable(SparkRoutes.AUTH) {
                                AuthScreen(
                                    isLoading = isAuthLoading,
                                    onSignInWithIdToken = { token, callback ->
                                        sessionViewModel.signInWithGoogleIdToken(token, callback)
                                    },
                                    onShowMessage = { sessionViewModel.showMessage(it) },
                                    onAuthSuccess = {
                                        sessionViewModel.markOnboardingSeen()
                                        val next = SparkRouteGuard.resolvePostAuthRoute(sessionViewModel.currentUser.value)
                                        navController.navigate(next) {
                                            popUpTo(SparkRoutes.AUTH) { inclusive = true }
                                        }
                                    }
                                )
                            }

                            composable(SparkRoutes.PROFILE_SETUP) {
                                ProfileSetupScreen(
                                    currentUser = currentUser,
                                    isSaving = isProfileSaving,
                                    onSaveStepProgress = { stepCompleted, name, username, birthDate, gender, interestedIn, city, country, interests, bio, newPhotoUri, clearPhoto, onResult ->
                                        sessionViewModel.saveOnboardingStepProgress(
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
                                            clearPhoto = clearPhoto,
                                            onComplete = onResult
                                        )
                                    },
                                    onCompleteProfile = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate, interestedIn, clearPhoto ->
                                        sessionViewModel.saveProfile(
                                            name = name,
                                            username = username,
                                            city = city,
                                            country = country,
                                            bio = bio,
                                            interests = interests,
                                            occupation = occ,
                                            education = edu,
                                            newPhotoUri = photoUri,
                                            gender = gender,
                                            birthDate = birthDate,
                                            interestedIn = interestedIn,
                                            clearPhoto = clearPhoto
                                        ) { ok ->
                                            if (ok) {
                                                navController.navigate(SparkRoutes.DISCOVER) {
                                                    popUpTo(SparkRoutes.PROFILE_SETUP) { inclusive = true }
                                                }
                                            }
                                        }
                                    },
                                    onShowMessage = { sessionViewModel.showMessage(it) }
                                )
                            }

                            composable(SparkRoutes.WELCOME_CARD) {
                                WelcomeShareCardScreen(
                                    currentUser = currentUser,
                                    onContinueToHome = {
                                        navController.navigate(SparkRoutes.DISCOVER) {
                                            popUpTo(SparkRoutes.WELCOME_CARD) { inclusive = true }
                                        }
                                    },
                                    onShowMessage = { sessionViewModel.showMessage(it) }
                                )
                            }

                            composable(SparkRoutes.DISCOVER) {
                                DiscoverScreen(
                                    currentUser = currentUser,
                                    users = discoverUsers,
                                    searchQuery = searchQuery,
                                    selectedInterest = selectedInterest,
                                    spotlightUntilMs = effectiveSpotlightUntilMs,
                                    isConnectedWith = { socialViewModel.isConnectedWith(it) },
                                    hasSentRequestTo = { socialViewModel.hasSentRequestTo(it) },
                                    incomingRequestFrom = { socialViewModel.incomingRequestFrom(it) },
                                    onSearchChange = { socialViewModel.updateSearchQuery(it) },
                                    onSelectInterest = { socialViewModel.selectInterestFilter(it) },
                                    onOpenUserDetail = { uid -> navController.navigate(SparkRoutes.userDetail(uid)) },
                                    onSendFriendRequest = { target ->
                                        socialViewModel.sendFriendRequest(currentUser, target) { ok, err ->
                                            sessionViewModel.showMessage(
                                                if (ok) "Match request sent to ${target.displayName}!"
                                                else (err ?: "Could not send request")
                                            )
                                        }
                                    },
                                    onCancelRequest = { reqId ->
                                        socialViewModel.declineOrCancelRequest(reqId) { ok ->
                                            if (ok) sessionViewModel.showMessage("Match request cancelled")
                                        }
                                    },
                                    onAcceptRequest = { req ->
                                        socialViewModel.acceptFriendRequest(req, currentUser) { ok ->
                                            if (ok) sessionViewModel.showMessage("You matched with ${req.senderName}!")
                                        }
                                    },
                                    onOpenChat = { uid -> openChatSafely(uid) },
                                    onSpotlightUnlocked = {},
                                    onShowMessage = { sessionViewModel.showMessage(it) },
                                    likedUserIds = sentProfileLikeIds,
                                    passedCount = dismissedDiscoverIds.size,
                                    unreadNotificationsCount = unreadNotificationsCount,
                                    devNoticeState = devNoticeState,
                                    onDismissDevNotice = { sessionViewModel.dismissDevNotice() },
                                    onOpenNotifications = { navController.navigate(SparkRoutes.NOTIFICATIONS) },
                                    onToggleProfileLike = { target ->
                                        val alreadyLiked = target.userId in sentProfileLikeIds
                                        if (alreadyLiked) {
                                            premiumViewModel.unlikeProfile(currentUser, target) { _, err ->
                                                sessionViewModel.showMessage(err ?: "Removed Like")
                                            }
                                        } else {
                                            premiumViewModel.performDiscoverSwipe(
                                                target = target,
                                                action = "LIKE",
                                                onSuccess = { res ->
                                                    sessionViewModel.showMessage(
                                                        if (res.isMutual) "It's a Match with ${target.displayName}!"
                                                        else "Liked ${target.displayName}"
                                                    )
                                                },
                                                onError = { err -> sessionViewModel.showMessage(err) }
                                            )
                                        }
                                    },
                                    onSwipeLike = { target ->
                                        premiumViewModel.performDiscoverSwipe(
                                            target = target,
                                            action = "LIKE",
                                            onSuccess = { res ->
                                                sessionViewModel.showMessage(
                                                    if (res.isMutual) "It's a Match with ${target.displayName}!"
                                                    else "Liked ${target.displayName}"
                                                )
                                            },
                                            onError = { err -> sessionViewModel.showMessage(err) }
                                        )
                                    },
                                    onSuperLike = { target -> handleSuperLike(target) },
                                    onPassUser = { target ->
                                        premiumViewModel.performDiscoverSwipe(
                                            target = target,
                                            action = "PASS",
                                            onSuccess = { socialViewModel.passUser(target.userId) },
                                            onError = { err -> sessionViewModel.showMessage(err) }
                                        )
                                    },
                                    onResetPassedProfiles = {
                                        socialViewModel.resetPassedProfiles()
                                    },
                                    searchResults = searchResults,
                                    isSearchingUsers = isSearchingUsers,
                                    isPremium = isEffectivePremium,
                                    canShowAds = canShowAds,
                                    remainingSwipes = if (!isEffectivePremium && quotaStatus.isLoaded) quotaStatus.remainingSwipes else null,
                                    isSwipeExhausted = !isEffectivePremium && quotaStatus.isLoaded && quotaStatus.isSwipeExhausted,
                                    onSwipeQuotaBlocked = {
                                        premiumViewModel.showLimitPopup(LimitPopupTrigger.SWIPE)
                                    },
                                    onUpgradeClick = {
                                        if (!isEffectivePremium && quotaStatus.isSwipeExhausted) {
                                            premiumViewModel.showLimitPopup(LimitPopupTrigger.SWIPE)
                                        } else {
                                            navController.navigate(SparkRoutes.PREMIUM)
                                        }
                                    },
                                    isSpotlightBusy = isRewardedFlowBusy,
                                    onRequestSpotlightBoost = {
                                        premiumViewModel.startRewardedAdForQuota(
                                            activity = this@MainActivity,
                                            adMobManager = adMobManager,
                                            purpose = RewardedAdPurpose.SPOTLIGHT
                                        ) { feedback ->
                                            sessionViewModel.showMessage(feedback)
                                        }
                                    },
                                    onSwipeActionWithLifecycle = { target, action, exitOrDisposedGate, onComplete ->
                                        when (action) {
                                            DiscoverSwipeAction.PASS -> {
                                                premiumViewModel.performDiscoverSwipe(
                                                    target = target,
                                                    action = "PASS",
                                                    onSuccess = {
                                                        socialViewModel.recordSwipeOutcome(
                                                            targetUid = target.userId,
                                                            isPass = true,
                                                            commitGate = exitOrDisposedGate
                                                        )
                                                        onComplete(true)
                                                    },
                                                    onQuotaBlocked = { onComplete(false) },
                                                    onError = { err ->
                                                        sessionViewModel.showMessage(err)
                                                        onComplete(false)
                                                    },
                                                    onDuplicate = { onComplete(false) }
                                                )
                                            }
                                            DiscoverSwipeAction.LIKE -> {
                                                premiumViewModel.performDiscoverSwipe(
                                                    target = target,
                                                    action = "LIKE",
                                                    onSuccess = { res ->
                                                        sessionViewModel.showMessage(
                                                            if (res.isMutual) "It's a Match with ${target.displayName}!"
                                                            else "Liked ${target.displayName}"
                                                        )
                                                        socialViewModel.recordSwipeOutcome(
                                                            targetUid = target.userId,
                                                            isPass = false,
                                                            commitGate = exitOrDisposedGate
                                                        )
                                                        onComplete(true)
                                                    },
                                                    onQuotaBlocked = { onComplete(false) },
                                                    onError = { err ->
                                                        sessionViewModel.showMessage(err)
                                                        onComplete(false)
                                                    },
                                                    onDuplicate = { onComplete(false) }
                                                )
                                            }
                                            DiscoverSwipeAction.SUPER_LIKE -> {
                                                handleSuperLike(
                                                    target = target,
                                                    commitGate = exitOrDisposedGate,
                                                    recordOutcomeOnSuccess = true,
                                                    onResult = onComplete
                                                )
                                            }
                                        }
                                    }
                                )
                            }

                            composable(SparkRoutes.CONNECTIONS) {
                                ConnectionsScreen(
                                    isPremium = isEffectivePremium,
                                    canShowAds = canShowAds,
                                    incomingRequests = incomingRequests,
                                    sentRequests = sentRequests,
                                    friends = friendProfiles,
                                    onAcceptRequest = { req ->
                                        socialViewModel.acceptFriendRequest(req, currentUser) { ok ->
                                            if (ok) sessionViewModel.showMessage("Connected with ${req.senderName}!")
                                        }
                                    },
                                    onDeclineRequest = { reqId ->
                                        socialViewModel.declineOrCancelRequest(reqId)
                                    },
                                    onCancelSentRequest = { reqId ->
                                        socialViewModel.declineOrCancelRequest(reqId)
                                    },
                                    onOpenUserDetail = { uid -> navController.navigate(SparkRoutes.userDetail(uid)) },
                                    onOpenChat = { uid -> openChatSafely(uid) },
                                    onExplorePeople = { navigateToTab(SparkRoutes.DISCOVER) }
                                )
                            }

                            composable(SparkRoutes.MESSAGES) {
                                MessagesScreen(
                                    conversations = conversations,
                                    onOpenChat = { uid -> openChatSafely(uid) },
                                    onExploreFriends = { navigateToTab(SparkRoutes.CONNECTIONS) }
                                )
                            }

                            composable(
                                route = SparkRoutes.CHAT_DETAIL,
                                arguments = listOf(navArgument("userId") { type = NavType.StringType })
                            ) { entry ->
                                val partnerId = Uri.decode(entry.arguments?.getString("userId").orEmpty())
                                ChatScreen(
                                    partnerId = partnerId,
                                    currentUser = currentUser,
                                    partner = activePartner,
                                    partnerPresence = activePartnerPresence,
                                    messages = activeMessages,
                                    isPartnerTyping = isPartnerTyping,
                                    isSendingMedia = isSendingMedia,
                                    onOpenChat = { messagingViewModel.openChat(currentUser.userId, partnerId) },
                                    onCloseChat = { messagingViewModel.closeChat(currentUser.userId) },
                                    onBack = { navController.popBackStack() },
                                    onOpenPartnerProfile = { uid -> navController.navigate(SparkRoutes.userDetail(uid)) },
                                    onSendText = { text ->
                                        messagingViewModel.sendText(
                                            sender = currentUser,
                                            partnerUid = partnerId,
                                            text = text,
                                            onQuotaUpdated = { res -> premiumViewModel.updateQuotaFromChatSend(res) },
                                            onQuotaExhausted = { err -> premiumViewModel.markChatQuotaExhausted(err) },
                                            onError = { err -> sessionViewModel.showMessage(err) }
                                        )
                                    },
                                    onSendImage = { uri ->
                                        messagingViewModel.sendImage(
                                            sender = currentUser,
                                            partnerUid = partnerId,
                                            imageUri = uri,
                                            onQuotaUpdated = { res -> premiumViewModel.updateQuotaFromChatSend(res) },
                                            onQuotaExhausted = { err -> premiumViewModel.markChatQuotaExhausted(err) },
                                            onError = { err -> sessionViewModel.showMessage(err) }
                                        )
                                    },
                                    isPremium = isEffectivePremium,
                                    remainingMessages = if (!isEffectivePremium && quotaStatus.isLoaded) quotaStatus.remainingMessages else null,
                                    onUpgradePrompt = if (!isEffectivePremium) {
                                        { premiumViewModel.showLimitPopup(LimitPopupTrigger.CHAT) }
                                    } else null,
                                    isSendingText = isSendingText,
                                    onSendTextWithResult = { text, onSent ->
                                        messagingViewModel.sendText(
                                            sender = currentUser,
                                            partnerUid = partnerId,
                                            text = text,
                                            onQuotaUpdated = { res -> premiumViewModel.updateQuotaFromChatSend(res) },
                                            onQuotaExhausted = { err -> premiumViewModel.markChatQuotaExhausted(err) },
                                            onSuccess = onSent,
                                            onError = { err -> sessionViewModel.showMessage(err) }
                                        )
                                    },
                                    onTypingChanged = { typing ->
                                        messagingViewModel.setTyping(currentUser.userId, typing)
                                    },
                                    onDraftChanged = { draftText ->
                                        messagingViewModel.onDraftTextChanged(currentUser.userId, draftText)
                                    },
                                    onUnsendMessage = { msgId -> messagingViewModel.unsendMessage(msgId) },
                                    onDeleteForMe = { msgId -> messagingViewModel.deleteMessageForMe(msgId, currentUser.userId) },
                                    onBlockUser = {
                                        socialViewModel.blockUser(currentUser.userId, partnerId) { ok ->
                                            if (ok) {
                                                sessionViewModel.showMessage("Member blocked")
                                                navController.popBackStack()
                                            }
                                        }
                                    },
                                    onReportUser = { reason, details ->
                                        sessionViewModel.submitReport(reportedUserId = partnerId, reason = reason, details = details)
                                    }
                                )
                            }

                            composable(
                                route = SparkRoutes.USER_DETAIL,
                                arguments = listOf(navArgument("userId") { type = NavType.StringType })
                            ) { entry ->
                                val targetUid = Uri.decode(entry.arguments?.getString("userId").orEmpty())
                                val isTargetConnected = remember(targetUid, friendProfiles) {
                                    friendProfiles.any { it.userId == targetUid }
                                }
                                val canObserveTargetPresence = isTargetConnected ||
                                    (targetUid.isNotBlank() && targetUid == currentUser.userId)
                                val detailPresence by remember(targetUid, canObserveTargetPresence) {
                                    if (canObserveTargetPresence) {
                                        socialViewModel.observeUserPresence(targetUid)
                                    } else {
                                        kotlinx.coroutines.flow.flowOf(null)
                                    }
                                }.collectAsStateWithLifecycle(initialValue = null)
                                UserProfileDetailScreen(
                                    userId = targetUid,
                                    currentUser = currentUser,
                                    loadUser = { socialViewModel.loadUserProfile(it) },
                                    partnerPresence = detailPresence,
                                    isConnected = isTargetConnected,
                                    isRequestSent = socialViewModel.hasSentRequestTo(targetUid),
                                    incomingRequest = socialViewModel.incomingRequestFrom(targetUid),
                                    onBack = { navController.popBackStack() },
                                    onSendRequest = { target ->
                                        socialViewModel.sendFriendRequest(currentUser, target) { ok, err ->
                                            sessionViewModel.showMessage(
                                                if (ok) "Match request sent!" else (err ?: "Could not send request")
                                            )
                                        }
                                    },
                                    onAcceptRequest = { req ->
                                        socialViewModel.acceptFriendRequest(req, currentUser) { ok ->
                                            if (ok) sessionViewModel.showMessage("You matched!")
                                        }
                                    },
                                    onCancelRequest = { reqId ->
                                        socialViewModel.declineOrCancelRequest(reqId) { ok ->
                                            if (ok) sessionViewModel.showMessage("Request cancelled")
                                        }
                                    },
                                    onRemoveFriend = { partnerUid ->
                                        socialViewModel.removeConnection(currentUser.userId, partnerUid) { ok ->
                                            if (ok) sessionViewModel.showMessage("Match removed")
                                        }
                                    },
                                    onOpenChat = { uid -> openChatSafely(uid) },
                                    onBlockUser = { target ->
                                        socialViewModel.blockUser(currentUser.userId, target) { ok ->
                                            if (ok) {
                                                sessionViewModel.showMessage("Member blocked")
                                                navController.popBackStack()
                                            }
                                        }
                                    },
                                    onReportUser = { uid, reason, details ->
                                        sessionViewModel.submitReport(reportedUserId = uid, reason = reason, details = details)
                                    },
                                    isProfileLiked = targetUid in sentProfileLikeIds,
                                    onToggleProfileLike = { target ->
                                        val alreadyLiked = target.userId in sentProfileLikeIds
                                        if (alreadyLiked) {
                                            premiumViewModel.unlikeProfile(currentUser, target) { _, err ->
                                                sessionViewModel.showMessage(err ?: "Removed Like")
                                            }
                                        } else {
                                            premiumViewModel.performDiscoverSwipe(
                                                target = target,
                                                action = "LIKE",
                                                onSuccess = { res ->
                                                    sessionViewModel.showMessage(
                                                        if (res.isMutual) "It's a Match with ${target.displayName}!"
                                                        else "Liked ${target.displayName}"
                                                    )
                                                },
                                                onError = { err -> sessionViewModel.showMessage(err) }
                                            )
                                        }
                                    },
                                    onSuperLike = { target -> handleSuperLike(target) },
                                    onRecordProfileVisit = { target ->
                                        premiumViewModel.recordProfileVisit(currentUser, target)
                                    },
                                    isSwipeExhausted = !isEffectivePremium && quotaStatus.isLoaded && quotaStatus.isSwipeExhausted,
                                    onSwipeQuotaBlocked = {
                                        premiumViewModel.showLimitPopup(LimitPopupTrigger.SWIPE)
                                    },
                                    isCurrentUserPremium = isEffectivePremium
                                )
                            }

                            composable(SparkRoutes.NOTIFICATIONS) {
                                NotificationsScreen(
                                    notifications = notifications,
                                    onBack = { navController.popBackStack() },
                                    onMarkAllRead = { sessionViewModel.markAllNotificationsRead() },
                                    onNotificationClick = { notif ->
                                        sessionViewModel.markNotificationRead(notif.notificationId)
                                        when (notif.type) {
                                            AppNotification.TYPE_FRIEND_REQUEST,
                                            AppNotification.TYPE_REQUEST_ACCEPTED -> navigateToTab(SparkRoutes.CONNECTIONS)
                                            AppNotification.TYPE_MESSAGE -> openChatSafely(notif.actorId)
                                            else -> if (notif.actorId.isNotBlank()) {
                                                navController.navigate(SparkRoutes.userDetail(notif.actorId))
                                            }
                                        }
                                    }
                                )
                            }

                            composable(SparkRoutes.PROFILE) {
                                ProfileScreen(
                                    currentUser = currentUser,
                                    friendsCount = friendProfiles.size,
                                    likedCount = sentProfileLikeIds.size,
                                    onEditProfile = { navController.navigate(SparkRoutes.EDIT_PROFILE) },
                                    onOpenSettings = { navController.navigate(SparkRoutes.SETTINGS) },
                                    isCurrentUserOnline = currentUserPresence.isOnline,
                                    isPremiumActive = isEffectivePremium,
                                    visitorsCount = profileVisitors.size,
                                    likesCount = profileLikes.size,
                                    onOpenPremium = { navController.navigate(SparkRoutes.PREMIUM) },
                                    onOpenVisitors = { navController.navigate(SparkRoutes.PROFILE_VISITORS) },
                                    onOpenWhoLikedMe = { navController.navigate(SparkRoutes.WHO_LIKED_ME) },
                                    avatarFrame = effectiveCustomization.avatarFrame,
                                    profileDecoration = effectiveCustomization.profileDecoration
                                )
                            }

                            composable(SparkRoutes.EDIT_PROFILE) {
                                EditProfileScreen(
                                    currentUser = currentUser,
                                    isSaving = isProfileSaving,
                                    onBack = { navController.popBackStack() },
                                    onSave = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate, interestedIn, clearPhoto ->
                                        sessionViewModel.saveProfile(
                                            name = name,
                                            username = username,
                                            city = city,
                                            country = country,
                                            bio = bio,
                                            interests = interests,
                                            occupation = occ,
                                            education = edu,
                                            newPhotoUri = photoUri,
                                            gender = gender,
                                            birthDate = birthDate,
                                            interestedIn = interestedIn,
                                            clearPhoto = clearPhoto
                                        ) { ok ->
                                            if (ok) navController.popBackStack()
                                        }
                                    },
                                    onShowMessage = { sessionViewModel.showMessage(it) }
                                )
                            }

                            composable(SparkRoutes.SETTINGS) {
                                SettingsScreen(
                                    themeMode = themeMode,
                                    soundEnabled = soundEnabled,
                                    blockedProfiles = blockedProfiles,
                                    onBack = { navController.popBackStack() },
                                    onSelectThemeMode = { sessionViewModel.setThemeMode(it) },
                                    onToggleSound = { sessionViewModel.setSoundEnabled(it) },
                                    onUnblockUser = { targetUid ->
                                        socialViewModel.unblockUser(currentUser.userId, targetUid) { ok ->
                                            if (ok) sessionViewModel.showMessage("Member unblocked")
                                        }
                                    },
                                    onSignOut = {
                                        sessionViewModel.signOut {
                                            navController.navigate(SparkRoutes.AUTH) {
                                                popUpTo(0) { inclusive = true }
                                            }
                                        }
                                    },
                                    onDeleteAccount = { callback ->
                                        sessionViewModel.deleteAccount { ok, err ->
                                            callback(ok, err)
                                            if (ok) {
                                                sessionViewModel.showMessage("Account deleted")
                                                navController.navigate(SparkRoutes.AUTH) {
                                                    popUpTo(0) { inclusive = true }
                                                }
                                            }
                                        }
                                    },
                                    onShowMessage = { sessionViewModel.showMessage(it) },
                                    onNotificationPermissionResult = { granted ->
                                        sessionViewModel.markNotificationPermissionPrompted()
                                        if (granted) {
                                            sessionViewModel.syncFcmTokenNow()
                                        }
                                    },
                                    feedbackSubmissionState = feedbackSubmissionState,
                                    onSubmitFeedback = { category, message, clientSubmissionId ->
                                        sessionViewModel.submitInAppFeedback(
                                            category = category,
                                            message = message,
                                            clientSubmissionId = clientSubmissionId
                                        )
                                    },
                                    onResetFeedbackState = {
                                        sessionViewModel.resetFeedbackSubmissionState()
                                    }
                                )
                            }

                            composable(SparkRoutes.PREMIUM) {
                                SparkMeetPremiumScreen(
                                    entitlement = premiumEntitlement,
                                    planOptions = premiumPlans,
                                    purchaseState = purchaseFlowState,
                                    onBack = { navController.popBackStack() },
                                    onSubscribe = { plan ->
                                        premiumViewModel.subscribe(this@MainActivity, plan)
                                    },
                                    onRestorePurchases = {
                                        premiumViewModel.restorePurchases()
                                    },
                                    onOpenVisitors = {
                                        navController.navigate(SparkRoutes.PROFILE_VISITORS)
                                    },
                                    onOpenWhoLikedMe = {
                                        navController.navigate(SparkRoutes.WHO_LIKED_ME)
                                    },
                                    onDismissFeedback = {
                                        premiumViewModel.clearPurchaseFeedback()
                                    },
                                    selectedThemeStyle = selectedPremiumTheme,
                                    selectedAvatarFrame = selectedAvatarFrame,
                                    selectedProfileDecoration = selectedProfileDecoration,
                                    onSelectThemeStyle = { style ->
                                        if (isEffectivePremium) {
                                            sessionViewModel.setPremiumThemeStyle(style)
                                        } else {
                                            sessionViewModel.showMessage("Upgrade to SparkMeet Premium to unlock custom themes.")
                                        }
                                    },
                                    onSelectAvatarFrame = { frame ->
                                        if (isEffectivePremium) {
                                            sessionViewModel.setPremiumAvatarFrame(frame)
                                        } else {
                                            sessionViewModel.showMessage("Upgrade to SparkMeet Premium to unlock avatar halo frames.")
                                        }
                                    },
                                    onSelectProfileDecoration = { deco ->
                                        if (isEffectivePremium) {
                                            sessionViewModel.setPremiumProfileDecoration(deco)
                                        } else {
                                            sessionViewModel.showMessage("Upgrade to SparkMeet Premium to unlock profile decorations.")
                                        }
                                    }
                                )
                            }

                            composable(SparkRoutes.PROFILE_VISITORS) {
                                ProfileVisitorsScreen(
                                    isPremiumActive = isEffectivePremium,
                                    isPremiumExpired = premiumEntitlement.isExpired,
                                    visitors = profileVisitors,
                                    onBack = { navController.popBackStack() },
                                    onOpenUserDetail = { uid ->
                                        navController.navigate(SparkRoutes.userDetail(uid))
                                    },
                                    onUpgradeClick = {
                                        navController.navigate(SparkRoutes.PREMIUM)
                                    },
                                    onRestoreClick = {
                                        premiumViewModel.restorePurchases()
                                    },
                                    isEntitlementLoading = isEntitlementLoading
                                )
                            }

                            composable(SparkRoutes.WHO_LIKED_ME) {
                                WhoLikedMeScreen(
                                    isPremiumActive = isEffectivePremium,
                                    isPremiumExpired = premiumEntitlement.isExpired,
                                    likes = profileLikes,
                                    onBack = { navController.popBackStack() },
                                    onOpenUserDetail = { uid ->
                                        navController.navigate(SparkRoutes.userDetail(uid))
                                    },
                                    onUpgradeClick = {
                                        navController.navigate(SparkRoutes.PREMIUM)
                                    },
                                    onRestoreClick = {
                                        premiumViewModel.restorePurchases()
                                    },
                                    isEntitlementLoading = isEntitlementLoading
                                )
                            }
                        }

                        if (showNotificationRationaleDialog && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            AlertDialog(
                                onDismissRequest = {
                                    showNotificationRationaleDialog = false
                                    sessionViewModel.markNotificationPermissionPrompted()
                                },
                                title = { SparkMeetDialogTitle("Never Miss a Match or Message") },
                                text = {
                                    Text(
                                        "Turn on notifications so you're alerted right away when someone accepts your request or sends you a message."
                                    )
                                },
                                confirmButton = {
                                    Button(
                                        onClick = {
                                            showNotificationRationaleDialog = false
                                            sessionViewModel.markNotificationPermissionPrompted()
                                            postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                        },
                                        modifier = Modifier.testTag("notification_rationale_allow_button")
                                    ) {
                                        Text("Enable Notifications")
                                    }
                                },
                                dismissButton = {
                                    TextButton(
                                        onClick = {
                                            showNotificationRationaleDialog = false
                                            sessionViewModel.markNotificationPermissionPrompted()
                                        },
                                        modifier = Modifier.testTag("notification_rationale_dismiss_button")
                                    ) {
                                        Text("Not Now")
                                    }
                                }
                            )
                        }

                        if (isUpdateDownloaded) {
                            Snackbar(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .padding(16.dp),
                                action = {
                                    Button(onClick = { inAppUpdateManager.completeUpdate() }) {
                                        Text("Restart & Update", fontWeight = FontWeight.Bold)
                                    }
                                }
                            ) {
                                Text("SparkMeet update ready to install!")
                            }
                        }

                        val popupTrigger = activeLimitPopup
                        if (popupTrigger != null && !isEffectivePremium) {
                            PremiumUpgradePopup(
                                trigger = popupTrigger,
                                planOptions = premiumPlans,
                                isPremiumActive = isEffectivePremium,
                                isUpgradeBusy = purchaseFlowState is PurchaseFlowState.Processing,
                                isRewardedAdBusy = isRewardedFlowBusy,
                                rewardedVerificationState = rewardedVerificationState,
                                onUpgrade = { plan ->
                                    premiumViewModel.subscribe(this@MainActivity, plan)
                                },
                                onWatchRewardedAd = {
                                    val purpose = if (popupTrigger == LimitPopupTrigger.CHAT) {
                                        RewardedAdPurpose.MESSAGES
                                    } else {
                                        RewardedAdPurpose.SWIPES
                                    }
                                    premiumViewModel.startRewardedAdForQuota(
                                        activity = this@MainActivity,
                                        adMobManager = adMobManager,
                                        purpose = purpose
                                    ) { feedback ->
                                        sessionViewModel.showMessage(feedback)
                                    }
                                },
                                onRecheckPendingReward = {
                                    premiumViewModel.recheckPendingRewardedSession { feedback ->
                                        sessionViewModel.showMessage(feedback)
                                    }
                                },
                                onViewAllPlans = {
                                    premiumViewModel.dismissLimitPopup()
                                    navController.navigate(SparkRoutes.PREMIUM)
                                },
                                onDismiss = {
                                    premiumViewModel.dismissLimitPopup()
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        if (intent == null) return
        val targetScreen = intent.getStringExtra("extra_target_screen")
            ?: intent.getStringExtra("type")?.lowercase()
            ?: if (intent.action == "OPEN_CHAT_ACTIVITY") "chat" else null
        val targetUid = intent.getStringExtra("extra_target_uid")
            ?: intent.getStringExtra("senderId")
            ?: intent.getStringExtra("userId")
            ?: ""
        if (!targetScreen.isNullOrBlank()) {
            sessionViewModel.handleDeepLink(targetScreen, targetUid)
        }
    }

    override fun onStart() {
        super.onStart()
        SparkActiveSessionManager.isAppInForeground = true
        sessionViewModel.onAppForegroundChanged(true)
        messagingViewModel.onAppForegrounded()
    }

    override fun onResume() {
        super.onResume()
        SparkActiveSessionManager.isAppInForeground = true
        if (::inAppUpdateManager.isInitialized) {
            inAppUpdateManager.onResume()
        }
        sessionViewModel.onAppForegroundChanged(true)
        val adManager = AdMobManager.getInstance(applicationContext)
        if (!sessionViewModel.isAuthenticated.value) {
            adManager.updateEntitlementStatus(AdEntitlementStatus.UNRESOLVED)
            return
        }
        if (premiumViewModel.entitlementResolutionState.value ==
            com.example.data.model.EntitlementResolutionState.RESOLVED_PREMIUM
        ) {
            adManager.updateEntitlementStatus(AdEntitlementStatus.PREMIUM)
        } else {
            // Keep fail-closed UNRESOLVED while fresh resume verification is in flight.
            adManager.updateEntitlementStatus(AdEntitlementStatus.UNRESOLVED)
        }
        // Never show an App Open Ad synchronously before async server entitlement verification completes.
        premiumViewModel.verifyEntitlementOnResume { confirmedAdState ->
            if (isFinishing ||
                isDestroyed ||
                !SparkActiveSessionManager.isAppInForeground ||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
            ) {
                return@verifyEntitlementOnResume
            }
            val resumeIsAuthOrSetup =
                !sessionViewModel.isAuthenticated.value || !sessionViewModel.currentUser.value.isFullyCompleted
            val mappedStatus = when {
                !sessionViewModel.isAuthenticated.value -> AdEntitlementStatus.UNRESOLVED
                confirmedAdState == AdEntitlementState.PREMIUM -> AdEntitlementStatus.PREMIUM
                confirmedAdState == AdEntitlementState.FREE -> AdEntitlementStatus.FREE
                else -> AdEntitlementStatus.UNRESOLVED
            }
            adManager.updateEntitlementStatus(mappedStatus)
            if (mappedStatus == AdEntitlementStatus.FREE && !resumeIsAuthOrSetup) {
                adManager.showAppOpenAdIfAvailable(this@MainActivity, resumeIsAuthOrSetup)
                adManager.preloadSecondaryRewardedAd()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        premiumViewModel.cancelPendingResumeVerification()
    }

    override fun onStop() {
        super.onStop()
        SparkActiveSessionManager.isAppInForeground = false
        sessionViewModel.onAppForegroundChanged(false)
        messagingViewModel.onAppBackgrounded()
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::inAppUpdateManager.isInitialized) {
            inAppUpdateManager.unregisterListener()
        }
    }
}
