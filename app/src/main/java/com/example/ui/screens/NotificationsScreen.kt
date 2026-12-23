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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.NotificationsNone
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.AppNotification
import com.example.ui.components.EmptyStateView
import com.example.ui.components.ProfileAvatar
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(
    notifications: List<AppNotification>,
    onBack: () -> Unit,
    onMarkAllRead: () -> Unit,
    onNotificationClick: (AppNotification) -> Unit
) {
    LaunchedEffect(Unit) {
        onMarkAllRead()
    }

    Scaffold(
        containerColor = PrimaryBackground,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = SecondaryBackground,
                        titleContentColor = PrimaryText,
                        navigationIconContentColor = SecondaryGold
                    ),
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SparkMeetLogoBadge(size = 28.dp, contentDescription = null)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Notifications")
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
                HorizontalDivider(color = BorderColor, thickness = 1.dp)
            }
        },
        modifier = Modifier.testTag("notifications_screen")
    ) { innerPadding ->
        if (notifications.isEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.NotificationsNone,
                title = "No notifications yet",
                subtitle = "Match requests, Likes, Super Likes, and new messages appear here.",
                modifier = Modifier
                    .fillMaxSize()
                    .background(PrimaryBackground)
                    .padding(innerPadding)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .background(PrimaryBackground)
                    .padding(innerPadding)
            ) {
                items(notifications, key = { it.notificationId }) { notif ->
                    Card(
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (notif.isRead) CardBackground else ElevatedSurface
                        ),
                        border = BorderStroke(
                            width = if (notif.isRead) 1.dp else 1.25.dp,
                            color = if (notif.isRead) BorderColor else SecondaryGold
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .clickable { onNotificationClick(notif) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(14.dp)
                        ) {
                            ProfileAvatar(
                                photoUrl = notif.actorPhotoUrl,
                                contentDescription = notif.actorName,
                                size = 46.dp
                            )
                            Spacer(modifier = Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = notif.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = PrimaryText
                                )
                                if (notif.body.isNotBlank()) {
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = notif.body,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SecondaryText,
                                        maxLines = 2
                                    )
                                }
                                if (notif.createdAt > 0L) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = DateUtils.getRelativeTimeSpanString(
                                            notif.createdAt,
                                            System.currentTimeMillis(),
                                            DateUtils.MINUTE_IN_MILLIS
                                        ).toString(),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = SecondaryGold
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
