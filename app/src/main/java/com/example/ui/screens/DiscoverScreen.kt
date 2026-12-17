package com.example.ui.screens

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.PersonSearch
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.ads.AdMobManager
import com.example.ads.AdaptiveBannerAdView
import com.example.data.model.FriendRequest
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.ui.components.DiscoverUserCard
import com.example.ui.components.EmptyStateView
import com.example.ui.components.InterestChip
import com.example.ui.components.SparkMeetLogoBadge

private tailrec fun Context.findDiscoverActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findDiscoverActivity()
    else -> null
}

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
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) { context.findDiscoverActivity() }
    val adMobManager = remember(context) { AdMobManager.getInstance(context) }
    val isSpotlightActive = spotlightUntilMs > System.currentTimeMillis()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .testTag("discover_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SparkMeetLogoBadge(size = 30.dp, contentDescription = null)
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    Text(
                        text = "Discover People",
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    Text(
                        text = "Find people who share your interests",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchChange,
                placeholder = { Text("Search by name, city, or hobby...") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { onSearchChange("") }) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search")
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("discover_search_input")
            )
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

        if (users.isEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.PersonSearch,
                title = "No members match right now",
                subtitle = "Try clearing your search filter or check back soon as new people join Matang Connect.",
                actionLabel = if (searchQuery.isNotEmpty() || selectedInterest != null) "Clear Filters" else null,
                onAction = if (searchQuery.isNotEmpty() || selectedInterest != null) {
                    {
                        onSearchChange("")
                        onSelectInterest(null)
                    }
                } else null,
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                if (!currentUser.isPremium) {
                    item(key = "spotlight_card") {
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer
                            ),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.padding(14.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.AutoAwesome,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = if (isSpotlightActive) "Spotlight Active" else "Profile Spotlight",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = if (isSpotlightActive) {
                                            "Your profile is highlighted to new friends right now."
                                        } else {
                                            "Watch a quick ad to highlight your profile for 30 min."
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f)
                                    )
                                }
                                if (!isSpotlightActive) {
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Button(
                                        onClick = {
                                            if (activity != null) {
                                                adMobManager.showRewardedAd(
                                                    activity = activity,
                                                    onRewardEarned = onSpotlightUnlocked,
                                                    onAdNotReady = {
                                                        onShowMessage("Ad is loading. Please try again in a few seconds.")
                                                    },
                                                    onAdDismissedWithoutReward = {
                                                        onShowMessage("Finish watching the ad to activate Spotlight.")
                                                    }
                                                )
                                            }
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.heightIn(min = 42.dp)
                                    ) {
                                        Text("Boost", fontWeight = FontWeight.SemiBold)
                                    }
                                }
                            }
                        }
                    }
                }

                itemsIndexed(users, key = { _, user -> user.userId }) { _, user ->
                    val connected = isConnectedWith(user.userId)
                    val sent = hasSentRequestTo(user.userId)
                    val incoming = incomingRequestFrom(user.userId)

                    DiscoverUserCard(
                        user = user,
                        isConnected = connected,
                        isRequestSent = sent,
                        hasIncomingRequest = incoming != null,
                        onCardClick = { onOpenUserDetail(user.userId) },
                        onPrimaryAction = {
                            when {
                                connected -> onOpenChat(user.userId)
                                incoming != null -> onAcceptRequest(incoming)
                                sent -> onCancelRequest("${currentUser.userId}_${user.userId}")
                                else -> onSendFriendRequest(user)
                            }
                        },
                        modifier = Modifier.widthIn(max = 600.dp)
                    )
                }
            }
        }

        AdaptiveBannerAdView(isPremium = currentUser.isPremium)
    }
}
