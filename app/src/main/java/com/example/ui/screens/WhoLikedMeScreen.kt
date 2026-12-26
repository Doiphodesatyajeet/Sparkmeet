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
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.model.ProfileLike
import com.example.ui.components.EmptyStateView
import com.example.ui.components.ProfileAvatar
import com.example.ui.components.SparkMeetBrandedLoadingView
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhoLikedMeScreen(
    isPremiumActive: Boolean,
    isPremiumExpired: Boolean,
    likes: List<ProfileLike>,
    onBack: () -> Unit,
    onOpenUserDetail: (String) -> Unit,
    onUpgradeClick: () -> Unit,
    onRestoreClick: () -> Unit,
    isEntitlementLoading: Boolean = false
) {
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
                    title = { Text("Who Liked Me", fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("who_liked_me_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
                HorizontalDivider(color = BorderColor, thickness = 1.dp)
            }
        },
        modifier = Modifier.testTag("who_liked_me_screen")
    ) { innerPadding ->
        if (!isPremiumActive && isEntitlementLoading) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(PrimaryBackground)
                    .padding(innerPadding)
                    .testTag("who_liked_me_entitlement_loading")
            ) {
                SparkMeetBrandedLoadingView(message = "Checking SparkMeet VIP status...")
            }
        } else if (!isPremiumActive) {
            PremiumFeatureGateCard(
                title = "Who Liked Me",
                description = "See everyone on SparkMeet who liked your profile with VIP membership.",
                isExpired = isPremiumExpired,
                onUpgradeClick = onUpgradeClick,
                onRestoreClick = onRestoreClick,
                modifier = Modifier.padding(innerPadding)
            )
        } else if (likes.isEmpty()) {
            EmptyStateView(
                icon = Icons.Outlined.FavoriteBorder,
                title = "No profile likes yet",
                subtitle = "When members like your profile, they will appear right here.",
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
                    .testTag("who_liked_me_list")
            ) {
                items(likes, key = { it.likerId }) { like ->
                    ProfileLikeRowCard(
                        like = like,
                        onClick = { onOpenUserDetail(like.likerId) },
                        modifier = Modifier.widthIn(max = 600.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun ProfileLikeRowCard(
    like: ProfileLike,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val formattedLikeTime = remember(like.createdAt) {
        formatLikeTimestamp(like.createdAt)
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = CardBackground),
        border = BorderStroke(1.dp, BorderColor),
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag("like_item_${like.likerId}")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp)
        ) {
            ProfileAvatar(
                photoUrl = like.likerPhotoUrl,
                contentDescription = like.displayName,
                size = 52.dp
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = like.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val subtitle = buildList {
                    like.likerUsername.takeIf { it.isNotBlank() }?.let {
                        add("@${it.removePrefix("@")}")
                    }
                    like.likerCity.takeIf { it.isNotBlank() }?.let { add(it) }
                    if (formattedLikeTime.isNotBlank()) add(formattedLikeTime)
                }.joinToString(" • ")
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Default.Favorite,
                contentDescription = null,
                tint = SecondaryGold,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

private fun formatLikeTimestamp(timestampMs: Long): String {
    if (timestampMs <= 0L) return ""
    val now = System.currentTimeMillis()
    val diff = now - timestampMs
    return if (diff in 0L..DateUtils.WEEK_IN_MILLIS) {
        DateUtils.getRelativeTimeSpanString(
            timestampMs,
            now,
            DateUtils.MINUTE_IN_MILLIS
        ).toString()
    } else {
        SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).format(Date(timestampMs))
    }
}
