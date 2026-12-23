package com.example.ui.screens

import android.text.format.DateUtils
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.ConversationSummary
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

@Composable
fun MessagesScreen(
    conversations: List<ConversationSummary>,
    onOpenChat: (String) -> Unit,
    onExploreFriends: () -> Unit
) {
    var search by remember { mutableStateOf("") }
    val filtered = remember(conversations, search) {
        val q = search.trim().lowercase()
        if (q.isBlank()) conversations
        else conversations.filter {
            it.partnerUser.displayName.lowercase().contains(q) ||
                it.lastMessage.lowercase().contains(q)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(PrimaryBackground)
            .statusBarsPadding()
            .testTag("messages_screen")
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
                        text = "Messages",
                        style = MaterialTheme.typography.headlineMedium,
                        color = PrimaryText
                    )
                    Text(
                        text = "Private real-time conversations",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryGold
                    )
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search conversations...", color = SecondaryText) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = SecondaryGold) },
                trailingIcon = {
                    if (search.isNotEmpty()) {
                        IconButton(
                            onClick = { search = "" },
                            modifier = Modifier.minimumInteractiveComponentSize()
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Clear search", tint = SecondaryText)
                        }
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
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (filtered.isEmpty()) {
            EmptyStateView(
                icon = Icons.AutoMirrored.Outlined.Chat,
                title = "No messages yet",
                subtitle = "Match with members in Discover and start a private conversation.",
                actionLabel = "View Matches",
                onAction = onExploreFriends,
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxSize()
            ) {
                items(filtered, key = { it.conversationId }) { item ->
                    val hasUnread = item.unreadCount > 0
                    Card(
                        shape = RoundedCornerShape(20.dp),
                        colors = CardDefaults.cardColors(containerColor = CardBackground),
                        border = BorderStroke(
                            width = if (hasUnread) 1.25.dp else 1.dp,
                            color = if (hasUnread) SecondaryGold else BorderColor
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .clickable { onOpenChat(item.partnerUser.userId) }
                            .testTag("conversation_${item.partnerUser.userId}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(14.dp)
                        ) {
                            ProfileAvatar(
                                photoUrl = item.partnerUser.primaryPhotoUrl,
                                contentDescription = item.partnerUser.displayName,
                                size = 54.dp,
                                showOnlineBadge = true,
                                isOnline = item.partnerUser.isOnline,
                                gender = item.partnerUser.gender
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = item.partnerUser.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = PrimaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (item.lastMessageTime > 0L) {
                                        val time = DateUtils.getRelativeTimeSpanString(
                                            item.lastMessageTime,
                                            System.currentTimeMillis(),
                                            DateUtils.MINUTE_IN_MILLIS
                                        ).toString()
                                        Text(
                                            text = time,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (hasUnread) SecondaryGold else SecondaryText
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = item.lastMessage.ifBlank { "Tap to start chatting" },
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (hasUnread) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (hasUnread) PrimaryText else SecondaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (hasUnread) {
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Badge(
                                            containerColor = PrimaryGold,
                                            contentColor = PrimaryBackground
                                        ) {
                                            Text(item.unreadCount.toString(), fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
