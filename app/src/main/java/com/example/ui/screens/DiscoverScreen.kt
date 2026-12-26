package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.foundation.clickable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ads.AdaptiveBannerAdView
import com.example.config.DevNoticeUiState
import com.example.data.model.FriendRequest
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.ui.components.DevNoticeBanner
import com.example.ui.components.DiscoverSwipeAction
import com.example.ui.components.DiscoverUserCard
import com.example.ui.components.EmptyStateView
import com.example.ui.components.InterestChip
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.DarkObsidianColors
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import com.example.ui.theme.SoftGold
import kotlinx.coroutines.Deferred

@Composable
fun DiscoverScreen(
    currentUser: UserProfile,
    users: List<UserProfile>,
    searchQuery: String,
    selectedInterest: String?,
    spotlightUntilMs: Long,
    isConnectedWith: (String) -> Boolean,
    hasSentRequestTo: (String) -> Boolean,
    incomingRequestFrom: (String) -> FriendRequest?,
    onSearchChange: (String) -> Unit,
    onSelectInterest: (String?) -> Unit,
    onOpenUserDetail: (String) -> Unit,
    onSendFriendRequest: (UserProfile) -> Unit,
    onCancelRequest: (String) -> Unit,
    onAcceptRequest: (FriendRequest) -> Unit,
    onOpenChat: (String) -> Unit,
    onSpotlightUnlocked: () -> Unit,
    onShowMessage: (String) -> Unit,
    likedUserIds: Set<String> = emptySet(),
    passedCount: Int = 0,
    unreadNotificationsCount: Int = 0,
    devNoticeState: DevNoticeUiState = DevNoticeUiState(),
    onDismissDevNotice: () -> Unit = {},
    onOpenNotifications: (() -> Unit)? = null,
    onToggleProfileLike: ((UserProfile) -> Unit)? = null,
    onSuperLike: ((UserProfile) -> Unit)? = null,
    onPassUser: ((UserProfile) -> Unit)? = null,
    onResetPassedProfiles: (() -> Unit)? = null,
    searchResults: List<UserProfile>? = null,
    isSearchingUsers: Boolean = false,
    onSwipeLike: ((UserProfile) -> Unit)? = null,
    isPremium: Boolean = currentUser.isPremium,
    canShowAds: Boolean = !isPremium,
    remainingSwipes: Int? = null,
    isSwipeExhausted: Boolean = false,
    onSwipeQuotaBlocked: (() -> Unit)? = null,
    onUpgradeClick: (() -> Unit)? = null,
    isSpotlightBusy: Boolean = false,
    onRequestSpotlightBoost: (() -> Unit)? = null,
    onSwipeActionResult: ((target: UserProfile, action: DiscoverSwipeAction, onComplete: (Boolean) -> Unit) -> Unit)? = null,
    onSwipeExitComplete: ((target: UserProfile, action: DiscoverSwipeAction) -> Unit)? = null,
    onSwipeActionWithLifecycle: ((target: UserProfile, action: DiscoverSwipeAction, exitOrDisposedGate: Deferred<Unit>, onComplete: (Boolean) -> Unit) -> Unit)? = null
) {
    val isSpotlightActive = spotlightUntilMs > System.currentTimeMillis()
    val isSearchMode = searchQuery.isNotBlank()
    val displayedUsers = if (isSearchMode && searchResults != null) searchResults else users
    var isSearchExpanded by rememberSaveable { mutableStateOf(searchQuery.isNotEmpty()) }
    var searchResultIndex by rememberSaveable(searchQuery, selectedInterest) { mutableIntStateOf(0) }
    val searchFocusRequester = remember { FocusRequester() }

    LaunchedEffect(isSearchExpanded) {
        if (isSearchExpanded) {
            runCatching { searchFocusRequester.requestFocus() }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PrimaryBackground)
            .statusBarsPadding()
            .testTag("discover_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    SparkMeetLogoBadge(size = 34.dp, contentDescription = null)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = "Discover",
                            style = MaterialTheme.typography.headlineMedium,
                            color = PrimaryText
                        )
                        Text(
                            text = buildString {
                                append("Curated matches")
                                val pref = currentUser.interestedIn.trim()
                                if (pref.isNotBlank()) {
                                    append(" • Showing: $pref")
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryGold,
                            modifier = Modifier.testTag("discover_preference_subtitle")
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = {
                            if (isSearchExpanded) {
                                onSearchChange("")
                                isSearchExpanded = false
                            } else {
                                isSearchExpanded = true
                            }
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("discover_search_button")
                    ) {
                        Icon(
                            imageVector = if (isSearchExpanded) Icons.Default.Close else Icons.Outlined.Search,
                            contentDescription = if (isSearchExpanded) "Close search" else "Search",
                            tint = SecondaryGold
                        )
                    }

                    if (onOpenNotifications != null) {
                        IconButton(
                            onClick = onOpenNotifications,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("home_notifications_button")
                        ) {
                            BadgedBox(
                                badge = {
                                    if (unreadNotificationsCount > 0) {
                                        Badge(
                                            containerColor = PrimaryGold,
                                            contentColor = PrimaryBackground
                                        ) {
                                            Text(
                                                text = if (unreadNotificationsCount > 99) "99+" else unreadNotificationsCount.toString(),
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Notifications,
                                    contentDescription = "Notifications",
                                    tint = SecondaryGold
                                )
                            }
                        }
                    }
                }
            }

            DevNoticeBanner(
                state = devNoticeState,
                onDismiss = onDismissDevNotice
            )

            AnimatedVisibility(
                visible = isSearchExpanded,
                enter = fadeIn(tween(180)) + expandVertically(tween(200)),
                exit = fadeOut(tween(150)) + shrinkVertically(tween(180))
            ) {
                Column {
                    Spacer(modifier = Modifier.height(10.dp))

                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = onSearchChange,
                        placeholder = { Text("Search by @username, user ID, name, city...", color = SecondaryText) },
                        leadingIcon = {
                            Icon(Icons.Outlined.Search, contentDescription = null, tint = SecondaryGold)
                        },
                        trailingIcon = {
                            IconButton(
                                onClick = {
                                    if (searchQuery.isNotEmpty()) {
                                        onSearchChange("")
                                    } else {
                                        isSearchExpanded = false
                                    }
                                },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = if (searchQuery.isNotEmpty()) "Clear search" else "Close search",
                                    tint = SecondaryText
                                )
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = CardBackground,
                            unfocusedContainerColor = CardBackground,
                            focusedBorderColor = SecondaryGold,
                            unfocusedBorderColor = BorderColor,
                            focusedTextColor = PrimaryText,
                            unfocusedTextColor = PrimaryText
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(searchFocusRequester)
                            .testTag("discover_search_input")
                    )
                }
            }
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                InterestChip(
                    label = "All",
                    selected = selectedInterest == null,
                    onClick = { onSelectInterest(null) }
                )
            }
            items(SOCIAL_INTEREST_OPTIONS) { interest ->
                InterestChip(
                    label = interest,
                    selected = selectedInterest == interest,
                    onClick = { onSelectInterest(interest) }
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        if (!isPremium && remainingSwipes != null) {
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = CardBackground,
                border = BorderStroke(1.dp, if (isSwipeExhausted) SecondaryGold else BorderColor),
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 2.dp)
                    .minimumInteractiveComponentSize()
                    .clip(RoundedCornerShape(999.dp))
                    .let { base ->
                        if (onUpgradeClick != null) base.clickable(onClick = onUpgradeClick) else base
                    }
                    .testTag("discover_quota_badge")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.WorkspacePremium,
                        contentDescription = null,
                        tint = SecondaryGold,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = if (isSwipeExhausted) {
                            "0 swipes left today • Tap to unlock more"
                        } else {
                            "$remainingSwipes daily swipes remaining"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isSwipeExhausted) SoftGold else SecondaryText
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
        }

        if (isSearchMode && isSearchingUsers && displayedUsers.isEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("discover_search_loading")
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = PrimaryGold)
                    Spacer(modifier = Modifier.height(12.dp))
                    Text(
                        text = "Searching members...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = SecondaryGold
                    )
                }
            }
        } else if (displayedUsers.isEmpty()) {
            val hasFilters = searchQuery.isNotEmpty() || selectedInterest != null
            val hasSkippedOnly = !hasFilters && passedCount > 0 && onResetPassedProfiles != null
            EmptyStateView(
                icon = Icons.Outlined.PersonSearch,
                title = if (hasSkippedOnly) "You've seen everyone for now" else "No members match right now",
                subtitle = when {
                    isSearchMode -> "No real member matched \"$searchQuery\". Try an exact @username, user ID, name, or city."
                    hasSkippedOnly -> "Review skipped profiles again or check back soon for new SparkMeet members."
                    currentUser.interestedIn.isNotBlank() && !currentUser.interestedIn.equals("Everyone", ignoreCase = true) ->
                        "No ${currentUser.interestedIn.lowercase()} match your current filter. Try clearing search filters or updating your preference in Profile."
                    else -> "Try clearing your search filter or check back soon as new members join SparkMeet."
                },
                actionLabel = when {
                    hasFilters -> "Clear Filters"
                    hasSkippedOnly -> "Show Skipped Profiles ($passedCount)"
                    else -> null
                },
                onAction = when {
                    hasFilters -> {
                        {
                            onSearchChange("")
                            onSelectInterest(null)
                        }
                    }
                    hasSkippedOnly -> onResetPassedProfiles
                    else -> null
                },
                modifier = Modifier.weight(1f)
            )
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                if (!isSearchMode && canShowAds) {
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = CardBackground),
                        border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Brush.linearGradient(DarkObsidianColors))
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            tint = SecondaryGold,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (isSpotlightActive) "Spotlight Active" else "Profile Spotlight",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = SoftGold
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = if (isSpotlightActive) {
                                            "Your profile is highlighted to compatible members right now."
                                        } else {
                                            "Watch a short ad to highlight your profile for 30 min."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SecondaryText,
                                        maxLines = 2
                                    )
                                }
                                if (!isSpotlightActive) {
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Button(
                                        onClick = {
                                            onRequestSpotlightBoost?.invoke()
                                                ?: onShowMessage("Profile Spotlight requires server-verified reward verification.")
                                        },
                                        enabled = !isSpotlightBusy,
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = PrimaryGold,
                                            contentColor = PrimaryBackground
                                        ),
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag("discover_spotlight_boost_button")
                                    ) {
                                        if (isSpotlightBusy) {
                                            CircularProgressIndicator(
                                                color = PrimaryBackground,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text("Verifying...", fontWeight = FontWeight.Bold)
                                        } else {
                                            Text("Boost", fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                if (!isSearchMode && passedCount > 0 && onResetPassedProfiles != null) {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = CardBackground,
                        border = BorderStroke(1.dp, BorderColor),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = "$passedCount skipped profile${if (passedCount == 1) "" else "s"} hidden",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText
                            )
                            TextButton(
                                onClick = onResetPassedProfiles,
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    tint = SecondaryGold,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Rewind", color = SecondaryGold, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                }

                if (isSearchMode) {
                    val clampedIndex = searchResultIndex.coerceIn(0, displayedUsers.lastIndex)
                    val activeSearchUser = displayedUsers[clampedIndex]
                    if (displayedUsers.size > 1) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .padding(bottom = 6.dp)
                        ) {
                            IconButton(
                                onClick = { if (clampedIndex > 0) searchResultIndex = clampedIndex - 1 },
                                enabled = clampedIndex > 0,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("discover_search_prev")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                                    contentDescription = "Previous match",
                                    tint = if (clampedIndex > 0) SecondaryGold else SecondaryText.copy(alpha = 0.4f)
                                )
                            }
                            Text(
                                text = "${clampedIndex + 1} of ${displayedUsers.size} matches",
                                style = MaterialTheme.typography.labelLarge,
                                color = SoftGold,
                                fontWeight = FontWeight.SemiBold
                            )
                            IconButton(
                                onClick = { if (clampedIndex < displayedUsers.lastIndex) searchResultIndex = clampedIndex + 1 },
                                enabled = clampedIndex < displayedUsers.lastIndex,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("discover_search_next")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = "Next match",
                                    tint = if (clampedIndex < displayedUsers.lastIndex) SecondaryGold else SecondaryText.copy(alpha = 0.4f)
                                )
                            }
                        }
                    }

                    BoxWithConstraints(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("discover_card_deck")
                    ) {
                        val cardHeight = (maxHeight - 8.dp).coerceIn(300.dp, 510.dp)
                        key(activeSearchUser.userId) {
                            val connected = isConnectedWith(activeSearchUser.userId)
                            val sent = hasSentRequestTo(activeSearchUser.userId)
                            val incoming = incomingRequestFrom(activeSearchUser.userId)
                            DiscoverUserCard(
                                user = activeSearchUser,
                                isConnected = connected,
                                isRequestSent = sent,
                                hasIncomingRequest = incoming != null,
                                onCardClick = { onOpenUserDetail(activeSearchUser.userId) },
                                onPrimaryAction = {
                                    when {
                                        connected -> onOpenChat(activeSearchUser.userId)
                                        incoming != null -> onAcceptRequest(incoming)
                                        sent -> onCancelRequest("${currentUser.userId}_${activeSearchUser.userId}")
                                        else -> onSendFriendRequest(activeSearchUser)
                                    }
                                },
                                isLiked = activeSearchUser.userId in likedUserIds,
                                showConnectAction = true,
                                enableSwipe = false,
                                cardHeight = cardHeight,
                                modifier = Modifier
                                    .widthIn(max = 600.dp)
                                    .clip(RoundedCornerShape(26.dp))
                            )
                        }
                    }
                } else {
                    val topUser = displayedUsers.first()
                    val nextUser = displayedUsers.getOrNull(1)
                    val density = LocalDensity.current

                    BoxWithConstraints(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("discover_card_deck")
                    ) {
                        val cardHeight = (maxHeight - 14.dp).coerceIn(300.dp, 510.dp)
                        val previewTranslationYPx = remember(density) { with(density) { 10.dp.toPx() } }

                        if (nextUser != null) {
                            key("preview_${nextUser.userId}") {
                                DiscoverUserCard(
                                    user = nextUser,
                                    isConnected = isConnectedWith(nextUser.userId),
                                    isRequestSent = hasSentRequestTo(nextUser.userId),
                                    hasIncomingRequest = incomingRequestFrom(nextUser.userId) != null,
                                    onCardClick = {},
                                    onPrimaryAction = {},
                                    isLiked = nextUser.userId in likedUserIds,
                                    showConnectAction = false,
                                    enableSwipe = false,
                                    isInteractive = false,
                                    cardHeight = cardHeight,
                                    cardTestTag = "discover_next_preview_${nextUser.userId}",
                                    modifier = Modifier
                                        .widthIn(max = 600.dp)
                                        .graphicsLayer {
                                            scaleX = 0.95f
                                            scaleY = 0.95f
                                            translationY = previewTranslationYPx
                                            alpha = 0.72f
                                        }
                                        .clip(RoundedCornerShape(26.dp))
                                )
                            }
                        }

                        key(topUser.userId) {
                            val connected = isConnectedWith(topUser.userId)
                            val sent = hasSentRequestTo(topUser.userId)
                            val incoming = incomingRequestFrom(topUser.userId)

                            DiscoverUserCard(
                                user = topUser,
                                isConnected = connected,
                                isRequestSent = sent,
                                hasIncomingRequest = incoming != null,
                                onCardClick = { onOpenUserDetail(topUser.userId) },
                                onPrimaryAction = {
                                    when {
                                        connected -> onOpenChat(topUser.userId)
                                        incoming != null -> onAcceptRequest(incoming)
                                        sent -> onCancelRequest("${currentUser.userId}_${topUser.userId}")
                                        else -> onSendFriendRequest(topUser)
                                    }
                                },
                                isLiked = topUser.userId in likedUserIds,
                                onLikeToggle = onToggleProfileLike?.let { callback ->
                                    {
                                        if (isSwipeExhausted && onSwipeQuotaBlocked != null) {
                                            onSwipeQuotaBlocked()
                                        } else {
                                            callback(topUser)
                                        }
                                    }
                                },
                                onSwipeLike = (onSwipeLike ?: onToggleProfileLike)?.let { callback ->
                                    {
                                        if (isSwipeExhausted && onSwipeQuotaBlocked != null) {
                                            onSwipeQuotaBlocked()
                                        } else {
                                            callback(topUser)
                                        }
                                    }
                                },
                                onSuperLike = onSuperLike?.let { callback ->
                                    {
                                        if (isSwipeExhausted && onSwipeQuotaBlocked != null) {
                                            onSwipeQuotaBlocked()
                                        } else {
                                            callback(topUser)
                                        }
                                    }
                                },
                                onPassClick = onPassUser?.let { callback ->
                                    {
                                        if (isSwipeExhausted && onSwipeQuotaBlocked != null) {
                                            onSwipeQuotaBlocked()
                                        } else {
                                            callback(topUser)
                                        }
                                    }
                                },
                                showConnectAction = false,
                                enableSwipe = true,
                                cardHeight = cardHeight,
                                isInteractive = true,
                                isSwipeExhausted = isSwipeExhausted,
                                onSwipeQuotaBlocked = onSwipeQuotaBlocked,
                                onSwipeDecision = onSwipeActionResult?.let { handler ->
                                    { action, onComplete ->
                                        handler(topUser, action, onComplete)
                                    }
                                },
                                onSwipeDecisionWithGate = onSwipeActionWithLifecycle?.let { handler ->
                                    { action, exitGate, onComplete ->
                                        handler(topUser, action, exitGate, onComplete)
                                    }
                                },
                                onExitComplete = onSwipeExitComplete?.let { exitHandler ->
                                    { action ->
                                        exitHandler(topUser, action)
                                    }
                                },
                                modifier = Modifier
                                    .widthIn(max = 600.dp)
                                    .clip(RoundedCornerShape(26.dp))
                            )
                        }
                    }
                }
            }
        }

        AdaptiveBannerAdView(isPremium = isPremium, isAdAllowed = canShowAds)
    }
}
