package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    onExplorePeople: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(if (incomingRequests.isNotEmpty()) 1 else 0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .testTag("connections_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SparkMeetLogoBadge(size = 30.dp, contentDescription = null)
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Friends & Requests",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
            Spacer(modifier = Modifier.height(12.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                SegmentedButton(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                    modifier = Modifier.testTag("connections_tab_friends")
                ) {
                    Text("Friends (${friends.size})")
                }
                SegmentedButton(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                    modifier = Modifier.testTag("connections_tab_requests")
                ) {
                    Text("Requests (${incomingRequests.size})")
                }
            }
        }

        if (selectedTab == 0) {
            if (friends.isEmpty()) {
                EmptyStateView(
                    icon = Icons.Outlined.Group,
                    title = "No friends connected yet",
                    subtitle = "Explore the Discover tab to meet people and send friend requests.",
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
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .clickable { onOpenUserDetail(friend.userId) }
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(14.dp)
                            ) {
                                ProfileAvatar(
                                    photoUrl = friend.primaryPhotoUrl,
                                    contentDescription = friend.displayName,
                                    size = 52.dp,
                                    showOnlineBadge = true,
                                    isOnline = friend.isOnline
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = friend.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = friend.displayLocation.ifBlank { friend.displayHandle },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                FilledTonalIconButton(
                                    onClick = { onOpenChat(friend.userId) },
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
            if (incomingRequests.isEmpty() && sentRequests.isEmpty()) {
                EmptyStateView(
                    icon = Icons.Outlined.MarkEmailRead,
                    title = "All caught up",
                    subtitle = "No pending friend requests right now.",
                    actionLabel = "Find Friends",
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
                    if (incomingRequests.isNotEmpty()) {
                        item {
                            Text(
                                text = "Incoming Requests",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 600.dp)
                                    .padding(vertical = 4.dp)
                            )
                        }
                        items(incomingRequests, key = { it.requestId }) { req ->
                            Card(
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 600.dp)
                                    .clickable { onOpenUserDetail(req.senderId) }
                            ) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ProfileAvatar(
                                            photoUrl = req.senderPhotoUrl,
                                            contentDescription = req.senderName,
                                            size = 48.dp
                                        )
                                        Spacer(modifier = Modifier.width(12.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(req.senderName, style = MaterialTheme.typography.titleMedium)
                                            if (req.senderCity.isNotBlank()) {
                                                Text(
                                                    text = req.senderCity,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        OutlinedButton(
                                            onClick = { onDeclineRequest(req.requestId) },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 44.dp)
                                        ) {
                                            Text("Decline")
                                        }
                                        Button(
                                            onClick = { onAcceptRequest(req) },
                                            shape = RoundedCornerShape(12.dp),
                                            modifier = Modifier
                                                .weight(1f)
                                                .heightIn(min = 44.dp)
                                        ) {
                                            Text("Accept")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (sentRequests.isNotEmpty()) {
                        item {
                            Text(
                                text = "Sent Requests",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 600.dp)
                                    .padding(top = 8.dp, bottom = 4.dp)
                            )
                        }
                        items(sentRequests, key = { it.requestId }) { req ->
                            Card(
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 600.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(14.dp)
                                ) {
                                    ProfileAvatar(
                                        photoUrl = req.receiverPhotoUrl,
                                        contentDescription = req.receiverName,
                                        size = 44.dp
                                    )
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Text(
                                        text = req.receiverName.ifBlank { "Member" },
                                        style = MaterialTheme.typography.titleSmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TextButton(onClick = { onCancelSentRequest(req.requestId) }) {
                                        Text("Cancel")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        AdaptiveBannerAdView(isPremium = isPremium)
    }
}
