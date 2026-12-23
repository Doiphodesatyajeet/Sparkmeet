package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ads.AdaptiveBannerAdView
import com.example.data.model.FriendRequest
import com.example.data.model.UserProfile
import com.example.ui.components.EmptyStateView
import com.example.ui.components.ProfileAvatar
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import com.example.ui.theme.SoftGold

@Composable
fun ConnectionsScreen(
    isPremium: Boolean,
    incomingRequests: List<FriendRequest>,
    sentRequests: List<FriendRequest>,
    friends: List<UserProfile>,
    onAcceptRequest: (FriendRequest) -> Unit,
    onDeclineRequest: (String) -> Unit,
    onCancelSentRequest: (String) -> Unit,
    onOpenUserDetail: (String) -> Unit,
    onOpenChat: (String) -> Unit,
    onExplorePeople: () -> Unit,
    canShowAds: Boolean = !isPremium
) {
    var selectedTab by remember { mutableIntStateOf(if (incomingRequests.isNotEmpty()) 1 else 0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PrimaryBackground)
            .statusBarsPadding()
            .testTag("connections_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SparkMeetLogoBadge(size = 34.dp, contentDescription = null)
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = "Matches & Requests",
                        style = MaterialTheme.typography.headlineMedium,
                        color = PrimaryText
                    )
                    Text(
                        text = "${friends.size} active matches • ${incomingRequests.size} waiting",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryGold
                    )
                }
            }
            Spacer(modifier = Modifier.height(14.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = PrimaryGold,
                        activeContentColor = PrimaryBackground,
                        inactiveContainerColor = CardBackground,
                        inactiveContentColor = SecondaryText,
                        activeBorderColor = SecondaryGold,
                        inactiveBorderColor = BorderColor
                    ),
                    modifier = Modifier.testTag("connections_tab_friends")
                ) {
                    Text("Matches (${friends.size})", fontWeight = FontWeight.SemiBold)
                }
                SegmentedButton(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = PrimaryGold,
                        activeContentColor = PrimaryBackground,
                        inactiveContainerColor = CardBackground,
                        inactiveContentColor = SecondaryText,
                        activeBorderColor = SecondaryGold,
                        inactiveBorderColor = BorderColor
                    ),
                    modifier = Modifier.testTag("connections_tab_requests")
                ) {
                    Text("Requests (${incomingRequests.size})", fontWeight = FontWeight.SemiBold)
                }
            }
        }

        if (selectedTab == 0) {
            if (friends.isEmpty()) {
                EmptyStateView(
                    icon = Icons.Outlined.FavoriteBorder,
                    title = "No matches yet",
                    subtitle = "Explore Discover to connect, Like, or send a Super Like.",
                    actionLabel = "Discover People",
                    onAction = onExplorePeople,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    items(friends, key = { it.userId }) { friend ->
                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = CardBackground),
                            border = BorderStroke(1.dp, BorderColor),
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { onOpenUserDetail(friend.userId) }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(14.dp)
                            ) {
                                ProfileAvatar(
                                    photoUrl = friend.primaryPhotoUrl,
                                    contentDescription = friend.displayName,
                                    size = 54.dp,
                                    showOnlineBadge = true,
                                    isOnline = friend.isOnline,
                                    gender = friend.gender
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = friend.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = PrimaryText,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = friend.displayLocation.ifBlank { friend.displayHandle },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SecondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FilledIconButton(
                                    onClick = { onOpenChat(friend.userId) },
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = PrimaryGold,
                                        contentColor = PrimaryBackground
                                    ),
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.Chat,
                                        contentDescription = "Chat with ${friend.displayName}"
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else {
            if (incomingRequests.isEmpty()) {
                EmptyStateView(
                    icon = Icons.Outlined.MarkEmailRead,
                    title = "All caught up",
                    subtitle = "No pending match requests right now.",
                    actionLabel = "Explore Discover",
                    onAction = onExplorePeople,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    item {
                        Text(
                            text = "Incoming Requests",
                            style = MaterialTheme.typography.titleSmall,
                            color = SecondaryGold,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .padding(vertical = 4.dp)
                        )
                    }
                    items(incomingRequests, key = { it.requestId }) { req ->
                        val isSuperLike = req.note.contains("Super Like", ignoreCase = true)
                        Card(
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.cardColors(containerColor = CardBackground),
                            border = BorderStroke(
                                width = if (isSuperLike) 1.5.dp else 1.dp,
                                color = if (isSuperLike) SecondaryGold else BorderColor
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .clickable { onOpenUserDetail(req.senderId) }
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    ProfileAvatar(
                                        photoUrl = req.senderPhotoUrl,
                                        contentDescription = req.senderName,
                                        size = 50.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Text(
                                                text = req.senderName,
                                                style = MaterialTheme.typography.titleMedium,
                                                color = PrimaryText,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            if (isSuperLike) {
                                                Surface(
                                                    shape = RoundedCornerShape(999.dp),
                                                    color = PrimaryGold.copy(alpha = 0.22f),
                                                    border = BorderStroke(1.dp, SecondaryGold)
                                                ) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.AutoAwesome,
                                                            contentDescription = null,
                                                            tint = SoftGold,
                                                            modifier = Modifier.size(12.dp)
                                                        )
                                                        Spacer(modifier = Modifier.width(4.dp))
                                                        Text(
                                                            text = "SUPER LIKE",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = SoftGold,
                                                            fontWeight = FontWeight.Bold
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (req.senderCity.isNotBlank()) {
                                            Text(
                                                text = req.senderCity,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = SecondaryText
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.height(14.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(
                                        onClick = { onDeclineRequest(req.requestId) },
                                        shape = RoundedCornerShape(14.dp),
                                        border = BorderStroke(1.dp, BorderColor),
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryText),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text("Decline", fontWeight = FontWeight.SemiBold)
                                    }
                                    Button(
                                        onClick = { onAcceptRequest(req) },
                                        shape = RoundedCornerShape(14.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = PrimaryGold,
                                            contentColor = PrimaryBackground
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                    ) {
                                        Text("Accept", fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        AdaptiveBannerAdView(isPremium = isPremium, isAdAllowed = canShowAds)
    }
}
