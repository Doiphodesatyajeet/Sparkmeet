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
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ads.AdMobManager
import com.example.data.model.AppNotification
import com.example.data.preferences.ThemeMode
import com.example.service.NotificationPermissionCoordinator
import com.example.service.SparkActiveSessionManager
import com.example.service.SparkNotificationHelper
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
            val spotlightUntilMs by sessionViewModel.spotlightUntilMs.collectAsStateWithLifecycle()
            val devNoticeState by sessionViewModel.devNoticeState.collectAsStateWithLifecycle()
            val notifications by sessionViewModel.notifications.collectAsStateWithLifecycle()
            val currentUserPresence by sessionViewModel.currentUserPresence.collectAsStateWithLifecycle()
            val notificationPermissionPrompted by sessionViewModel.notificationPermissionPrompted.collectAsStateWithLifecycle()
            val feedbackMessage by sessionViewModel.feedbackMessage.collectAsStateWithLifecycle()
            val pendingDeepLink by sessionViewModel.pendingDeepLink.collectAsStateWithLifecycle()
            val isUpdateDownloaded by inAppUpdateManager.isUpdateDownloaded.collectAsStateWithLifecycle()

            val posts by socialViewModel.posts.collectAsStateWithLifecycle()
            val isLoadingFeed by socialViewModel.isLoadingFeed.collectAsStateWithLifecycle()
            val comments by socialViewModel.comments.collectAsStateWithLifecycle()
            val discoverUsers by socialViewModel.discoverUsers.collectAsStateWithLifecycle()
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

            val premiumEntitlement by premiumViewModel.entitlementState.collectAsStateWithLifecycle()
            val premiumPlans by premiumViewModel.planOptions.collectAsStateWithLifecycle()
            val purchaseFlowState by premiumViewModel.purchaseState.collectAsStateWithLifecycle()
            val profileVisitors by premiumViewModel.profileVisitors.collectAsStateWithLifecycle()
            val profileLikes by premiumViewModel.profileLikes.collectAsStateWithLifecycle()
            val sentProfileLikeIds by premiumViewModel.sentProfileLikeIds.collectAsStateWithLifecycle()
            val isEffectivePremium = premiumEntitlement.isActive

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

            LaunchedEffect(isEffectivePremium) {
                AdMobManager.getInstance(applicationContext).updatePremiumStatus(isEffectivePremium)
            }

            LaunchedEffect(feedbackMessage) {
                feedbackMessage?.let { msg ->
                    Toast.makeText(this@MainActivity, msg, Toast.LENGTH_SHORT).show()
                    sessionViewModel.clearMessage()
                }
            }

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

            // Request Android 13+ POST_NOTIFICATIONS once immediately after login if not yet granted or prompted
            LaunchedEffect(
                isAuthCheckCompleted,
                isAuthenticated,
                currentRoute,
                notificationPermissionPrompted
            ) {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return@LaunchedEffect
                val isOnAuthenticatedRoute = currentRoute != null && currentRoute !in SparkRoutes.preOnboardingRoutes
                val isPermissionGranted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED

                if (isAuthenticated && isPermissionGranted && notificationPermissionPrompted == false) {
                    sessionViewModel.markNotificationPermissionPrompted()
                }

                if (NotificationPermissionCoordinator.shouldRequestNotificationPermissionAfterLogin(
                        sdkInt = Build.VERSION.SDK_INT,
                        isAuthenticated = isAuthenticated,
                        isAuthCheckCompleted = isAuthCheckCompleted,
                        isOnAuthenticatedRoute = isOnAuthenticatedRoute,
                        isPermissionGranted = isPermissionGranted,
                        hasAlreadyPrompted = notificationPermissionPrompted
                    )
                ) {
                    sessionViewModel.markNotificationPermissionPrompted()
                    postNotificationsLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            // Deep link navigation when authenticated & setup complete
            LaunchedEffect(pendingDeepLink, isAuthCheckCompleted, isAuthenticated, currentUser.isFullyCompleted) {
                val link = pendingDeepLink
                if (link != null && isAuthCheckCompleted && isAuthenticated && currentUser.isFullyCompleted) {
                    val (screen, targetUid) = link
                    when (screen) {
                        "chat" -> if (targetUid.isNotBlank()) {
                            navController.navigate(SparkRoutes.chatDetail(targetUid)) {
                                launchSingleTop = true
                            }
                        } else {
                            navController.navigate(SparkRoutes.MESSAGES) {
                                launchSingleTop = true
                            }
                        }
                        "connections" -> navController.navigate(SparkRoutes.CONNECTIONS)
                        "notifications" -> navController.navigate(SparkRoutes.NOTIFICATIONS)
                        else -> navController.navigate(SparkRoutes.HOME)
                    }
                    sessionViewModel.consumeDeepLink()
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

            val showBottomBar = currentRoute in SparkRoutes.bottomTabRoutes
            val unreadNotificationsCount = notifications.count { !it.isRead }

            SparkMeetTheme(darkTheme = useDarkTheme) {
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
                                    onSaveProfile = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate ->
                                        sessionViewModel.saveProfile(
                                            name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate
                                        ) { ok ->
                                            if (ok) {
                                                navController.navigate(SparkRoutes.WELCOME_CARD) {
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
                                        navController.navigate(SparkRoutes.HOME) {
                                            popUpTo(SparkRoutes.WELCOME_CARD) { inclusive = true }
                                        }
                                    },
                                    onShowMessage = { sessionViewModel.showMessage(it) }
                                )
                            }

                            composable(SparkRoutes.HOME) {
                                HomeFeedScreen(
                                    currentUser = currentUser,
                                    posts = posts,
                                    comments = comments,
                                    isLoading = isLoadingFeed,
                                    unreadNotificationsCount = unreadNotificationsCount,
                                    devNoticeState = devNoticeState,
                                    onDismissDevNotice = { sessionViewModel.dismissDevNotice() },
                                    onOpenNotifications = { navController.navigate(SparkRoutes.NOTIFICATIONS) },
                                    onOpenCreatePost = { navController.navigate(SparkRoutes.CREATE_POST) },
                                    onOpenUserDetail = { uid ->
                                        if (uid == currentUser.userId) navigateToTab(SparkRoutes.PROFILE)
                                        else navController.navigate(SparkRoutes.userDetail(uid))
                                    },
                                    onToggleLike = { post -> socialViewModel.toggleLike(post, currentUser) },
                                    onOpenComments = { post -> socialViewModel.openPostComments(post.postId) },
                                    onAddComment = { post, text ->
                                        socialViewModel.addComment(post, currentUser, text)
                                    },
                                    onDeletePost = { post ->
                                        socialViewModel.deletePost(post.postId) { ok ->
                                            if (ok) sessionViewModel.showMessage("Post deleted")
                                        }
                                    },
                                    onReportPost = { post, reason, details ->
                                        sessionViewModel.submitReport(
                                            reportedUserId = post.authorId,
                                            reportedPostId = post.postId,
                                            reason = reason,
                                            details = details
                                        )
                                    }
                                )
                            }

                            composable(SparkRoutes.CREATE_POST) {
                                val isPublishing by socialViewModel.isCreatingPost.collectAsStateWithLifecycle()
                                CreatePostScreen(
                                    currentUser = currentUser,
                                    isPublishing = isPublishing,
                                    onBack = { navController.popBackStack() },
                                    onPublishPost = { caption, imageUri, tags ->
                                        socialViewModel.createPost(currentUser, caption, imageUri, tags) { ok, err ->
                                            if (ok) {
                                                sessionViewModel.showMessage("Post published!")
                                                AdMobManager.getInstance(applicationContext).onSocialTransition(this@MainActivity)
                                                navController.popBackStack()
                                            } else {
                                                sessionViewModel.showMessage(err ?: "Could not publish post")
                                            }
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
                                    spotlightUntilMs = spotlightUntilMs,
                                    isConnectedWith = { socialViewModel.isConnectedWith(it) },
                                    hasSentRequestTo = { socialViewModel.hasSentRequestTo(it) },
                                    incomingRequestFrom = { socialViewModel.incomingRequestFrom(it) },
                                    onSearchChange = { socialViewModel.updateSearchQuery(it) },
                                    onSelectInterest = { socialViewModel.selectInterestFilter(it) },
                                    onOpenUserDetail = { uid -> navController.navigate(SparkRoutes.userDetail(uid)) },
                                    onSendFriendRequest = { target ->
                                        socialViewModel.sendFriendRequest(currentUser, target) { ok, err ->
                                            sessionViewModel.showMessage(
                                                if (ok) "Friend request sent to ${target.displayName}!"
                                                else (err ?: "Could not send request")
                                            )
                                        }
                                    },
                                    onCancelRequest = { reqId ->
                                        socialViewModel.declineOrCancelRequest(reqId) { ok ->
                                            if (ok) sessionViewModel.showMessage("Friend request cancelled")
                                        }
                                    },
                                    onAcceptRequest = { req ->
                                        socialViewModel.acceptFriendRequest(req, currentUser) { ok ->
                                            if (ok) sessionViewModel.showMessage("You are now friends with ${req.senderName}!")
                                        }
                                    },
                                    onOpenChat = { uid -> navController.navigate(SparkRoutes.chatDetail(uid)) },
                                    onSpotlightUnlocked = { sessionViewModel.activateProfileSpotlight() },
                                    onShowMessage = { sessionViewModel.showMessage(it) }
                                )
                            }

                            composable(SparkRoutes.CONNECTIONS) {
                                ConnectionsScreen(
                                    isPremium = isEffectivePremium,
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
                                    onOpenChat = { uid -> navController.navigate(SparkRoutes.chatDetail(uid)) },
                                    onExplorePeople = { navigateToTab(SparkRoutes.DISCOVER) }
                                )
                            }

                            composable(SparkRoutes.MESSAGES) {
                                MessagesScreen(
                                    conversations = conversations,
                                    onOpenChat = { uid -> navController.navigate(SparkRoutes.chatDetail(uid)) },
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
                                        messagingViewModel.sendText(currentUser, partnerId, text) { err ->
                                            sessionViewModel.showMessage(err)
                                        }
                                    },
                                    onSendImage = { uri ->
                                        messagingViewModel.sendImage(currentUser, partnerId, uri) { err ->
                                            sessionViewModel.showMessage(err)
                                        }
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
                                    allPosts = posts,
                                    loadUser = { socialViewModel.loadUserProfile(it) },
                                    partnerPresence = detailPresence,
                                    isConnected = isTargetConnected,
                                    isRequestSent = socialViewModel.hasSentRequestTo(targetUid),
                                    incomingRequest = socialViewModel.incomingRequestFrom(targetUid),
                                    onBack = { navController.popBackStack() },
                                    onSendRequest = { target ->
                                        socialViewModel.sendFriendRequest(currentUser, target) { ok, err ->
                                            sessionViewModel.showMessage(
                                                if (ok) "Friend request sent!" else (err ?: "Could not send request")
                                            )
                                        }
                                    },
                                    onAcceptRequest = { req ->
                                        socialViewModel.acceptFriendRequest(req, currentUser) { ok ->
                                            if (ok) sessionViewModel.showMessage("Friend request accepted!")
                                        }
                                    },
                                    onCancelRequest = { reqId ->
                                        socialViewModel.declineOrCancelRequest(reqId) { ok ->
                                            if (ok) sessionViewModel.showMessage("Request cancelled")
                                        }
                                    },
                                    onRemoveFriend = { partnerUid ->
                                        socialViewModel.removeConnection(currentUser.userId, partnerUid) { ok ->
                                            if (ok) sessionViewModel.showMessage("Removed from friends")
                                        }
                                    },
                                    onOpenChat = { uid -> navController.navigate(SparkRoutes.chatDetail(uid)) },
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
                                    onToggleLike = { post -> socialViewModel.toggleLike(post, currentUser) },
                                    isProfileLiked = targetUid in sentProfileLikeIds,
                                    onToggleProfileLike = { target ->
                                        premiumViewModel.toggleProfileLike(currentUser, target) { _, err ->
                                            if (!err.isNullOrBlank()) {
                                                sessionViewModel.showMessage(err)
                                            }
                                        }
                                    },
                                    onRecordProfileVisit = { target ->
                                        premiumViewModel.recordProfileVisit(currentUser, target)
                                    }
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
                                            AppNotification.TYPE_MESSAGE -> if (notif.actorId.isNotBlank()) {
                                                navController.navigate(SparkRoutes.chatDetail(notif.actorId))
                                            }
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
                                    allPosts = posts,
                                    isCurrentUserOnline = currentUserPresence.isOnline,
                                    isPremiumActive = isEffectivePremium,
                                    visitorsCount = profileVisitors.size,
                                    likesCount = profileLikes.size,
                                    onOpenPremium = { navController.navigate(SparkRoutes.PREMIUM) },
                                    onOpenVisitors = { navController.navigate(SparkRoutes.PROFILE_VISITORS) },
                                    onOpenWhoLikedMe = { navController.navigate(SparkRoutes.WHO_LIKED_ME) },
                                    onEditProfile = { navController.navigate(SparkRoutes.EDIT_PROFILE) },
                                    onOpenSettings = { navController.navigate(SparkRoutes.SETTINGS) },
                                    onCreatePost = { navController.navigate(SparkRoutes.CREATE_POST) },
                                    onToggleLike = { post -> socialViewModel.toggleLike(post, currentUser) },
                                    onDeletePost = { post ->
                                        socialViewModel.deletePost(post.postId) { ok ->
                                            if (ok) sessionViewModel.showMessage("Post deleted")
                                        }
                                    }
                                )
                            }

                            composable(SparkRoutes.EDIT_PROFILE) {
                                EditProfileScreen(
                                    currentUser = currentUser,
                                    isSaving = isProfileSaving,
                                    onBack = { navController.popBackStack() },
                                    onSave = { name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate ->
                                        sessionViewModel.saveProfile(
                                            name, username, city, country, bio, interests, occ, edu, photoUri, gender, birthDate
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
                                    }
                                )
                            }

                            composable(SparkRoutes.PREMIUM) {
                                MatangPremiumScreen(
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
                                    }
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
                                    }
                                )
                            }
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
                                Text("Matang Connect update ready to install!")
                            }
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
        val isAuthOrSetup = !sessionViewModel.isAuthenticated.value || !sessionViewModel.currentUser.value.isFullyCompleted
        val adManager = AdMobManager.getInstance(applicationContext)
        adManager.showAppOpenAdIfAvailable(this, isAuthOrSetup)
        adManager.preloadSecondaryRewardedAd()
    }

    override fun onPause() {
        super.onPause()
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
