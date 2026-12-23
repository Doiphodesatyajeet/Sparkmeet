package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.School
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WorkOutline
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.PremiumCustomizationResolver
import com.example.data.model.PremiumProfileDecoration
import com.example.data.model.PremiumThemeStyle
import com.example.data.model.UserProfile
import com.example.ui.components.InterestChip
import com.example.ui.components.ProfileAvatar
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.components.SparkPremiumBadgeChip
import com.example.ui.components.SparkPrimaryButton
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.DarkObsidianColors
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.RoyalGoldColors
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import com.example.ui.theme.SoftGold

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    currentUser: UserProfile,
    friendsCount: Int,
    onEditProfile: () -> Unit,
    onOpenSettings: () -> Unit,
    likedCount: Int = 0,
    isCurrentUserOnline: Boolean = true,
    isPremiumActive: Boolean = false,
    visitorsCount: Int = 0,
    likesCount: Int = 0,
    onOpenPremium: () -> Unit = {},
    onOpenVisitors: () -> Unit = {},
    onOpenWhoLikedMe: () -> Unit = {},
    avatarFrame: PremiumAvatarFrame = PremiumAvatarFrame.CLASSIC_GOLD,
    profileDecoration: PremiumProfileDecoration = PremiumProfileDecoration.STANDARD
) {
    val effectiveCustomization = PremiumCustomizationResolver.resolve(
        selectedTheme = PremiumThemeStyle.OBSIDIAN_GOLD,
        selectedFrame = avatarFrame,
        selectedDecoration = profileDecoration,
        isPremiumActive = isPremiumActive
    )
    val heroCardBorder = when (effectiveCustomization.profileDecoration) {
        PremiumProfileDecoration.STANDARD -> BorderStroke(1.dp, BorderColor)
        PremiumProfileDecoration.GOLDEN_AURA -> BorderStroke(1.75.dp, SecondaryGold.copy(alpha = 0.85f))
        PremiumProfileDecoration.FILIGREE_CREST -> BorderStroke(2.25.dp, Brush.linearGradient(RoyalGoldColors))
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            .background(PrimaryBackground)
            .statusBarsPadding()
            .testTag("profile_screen")
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .padding(horizontal = 4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SparkMeetLogoBadge(size = 34.dp, contentDescription = null)
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = "My Profile",
                        style = MaterialTheme.typography.headlineMedium,
                        color = PrimaryText
                    )
                }
                IconButton(
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("profile_settings_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = "Settings",
                        tint = SecondaryGold
                    )
                }
            }
        }

        item {
            Card(
                shape = RoundedCornerShape(26.dp),
                colors = CardDefaults.cardColors(containerColor = CardBackground),
                border = heroCardBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(22.dp)
                ) {
                    if (effectiveCustomization.profileDecoration == PremiumProfileDecoration.FILIGREE_CREST) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .padding(bottom = 10.dp)
                                .testTag("profile_decoration_crest")
                        ) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = SecondaryGold,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = "ROYAL CREST MEMBER",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.ExtraBold,
                                color = SoftGold
                            )
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = null,
                                tint = SecondaryGold,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                    ProfileAvatar(
                        photoUrl = currentUser.primaryPhotoUrl,
                        contentDescription = currentUser.displayName,
                        size = 104.dp,
                        showOnlineBadge = true,
                        isOnline = isCurrentUserOnline,
                        gender = currentUser.gender,
                        premiumFrame = effectiveCustomization.avatarFrame,
                        isPremiumMember = isPremiumActive
                    )
                    Spacer(modifier = Modifier.height(14.dp))
                    val headline = currentUser.effectiveAge?.let { age ->
                        "${currentUser.displayName}, $age"
                    } ?: currentUser.displayName
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = PrimaryText
                    )
                    if (isPremiumActive) {
                        Spacer(modifier = Modifier.height(6.dp))
                        SparkPremiumBadgeChip(label = "SPARKMEET VIP")
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = listOfNotNull(
                            currentUser.displayHandle,
                            currentUser.displayLocation.takeIf { it.isNotBlank() }
                        ).joinToString(" • "),
                        style = MaterialTheme.typography.bodyMedium,
                        color = SecondaryGold
                    )

                    Spacer(modifier = Modifier.height(18.dp))

                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = SecondaryBackground,
                        border = BorderStroke(1.dp, BorderColor),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 14.dp)
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = friendsCount.toString(),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = SecondaryGold
                                )
                                Text(
                                    text = "Total Matches",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SecondaryText
                                )
                            }
                            VerticalDivider(
                                color = BorderColor,
                                modifier = Modifier.height(34.dp)
                            )
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Text(
                                    text = likedCount.toString(),
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = SecondaryGold
                                )
                                Text(
                                    text = "Likes Sent",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SecondaryText
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                    SparkPrimaryButton(
                        text = "Edit Profile",
                        icon = Icons.Default.Edit,
                        onClick = onEditProfile,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 50.dp)
                            .testTag("edit_profile_button")
                    )
                }
            }
        }

        // Dating Identity & Preferences Summary Card
        if (currentUser.effectiveBio.isNotBlank() ||
            currentUser.interestedIn.isNotBlank() ||
            currentUser.gender.isNotBlank() ||
            currentUser.occupation.isNotBlank() ||
            currentUser.education.isNotBlank() ||
            currentUser.allInterests.isNotEmpty()
        ) {
            item {
                Card(
                    shape = RoundedCornerShape(22.dp),
                    colors = CardDefaults.cardColors(containerColor = CardBackground),
                    border = BorderStroke(1.dp, BorderColor),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.padding(18.dp)
                    ) {
                        Text(
                            text = "About & Dating Preferences",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = SecondaryGold
                        )

                        if (currentUser.effectiveBio.isNotBlank()) {
                            Text(
                                text = currentUser.effectiveBio,
                                style = MaterialTheme.typography.bodyLarge,
                                color = PrimaryText
                            )
                        }

                        if (currentUser.gender.isNotBlank() || currentUser.interestedIn.isNotBlank()) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (currentUser.gender.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = ElevatedSurface,
                                        border = BorderStroke(1.dp, BorderColor)
                                    ) {
                                        Text(
                                            text = "Gender: ${currentUser.gender}",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = PrimaryText,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                                if (currentUser.interestedIn.isNotBlank()) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = PrimaryGold.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.6f))
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Outlined.FavoriteBorder,
                                                contentDescription = null,
                                                tint = SecondaryGold,
                                                modifier = Modifier.size(14.dp)
                                            )
                                            Spacer(modifier = Modifier.width(5.dp))
                                            Text(
                                                text = "Looking to meet: ${currentUser.interestedIn}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = SoftGold,
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        if (currentUser.occupation.isNotBlank() || currentUser.education.isNotBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (currentUser.occupation.isNotBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Outlined.WorkOutline,
                                            contentDescription = null,
                                            tint = SecondaryGold,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = currentUser.occupation,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SecondaryText
                                        )
                                    }
                                }
                                if (currentUser.education.isNotBlank()) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Outlined.School,
                                            contentDescription = null,
                                            tint = SecondaryGold,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = currentUser.education,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SecondaryText
                                        )
                                    }
                                }
                            }
                        }

                        if (currentUser.allInterests.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                currentUser.allInterests.forEach { InterestChip(label = it, selected = true) }
                            }
                        }
                    }
                }
            }
        }

        // SparkMeet Premium VIP Card
        item {
            Card(
                shape = RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = CardBackground),
                border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .testTag("profile_premium_section")
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(18.dp))
                            .background(Brush.linearGradient(colors = DarkObsidianColors))
                            .clickable(onClick = onOpenPremium)
                            .padding(16.dp)
                            .testTag("profile_open_premium_button")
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
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(Brush.linearGradient(RoyalGoldColors))
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WorkspacePremium,
                                        contentDescription = null,
                                        tint = PrimaryBackground,
                                        modifier = Modifier.size(24.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = "SparkMeet Premium",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = SecondaryGold
                                    )
                                    Text(
                                        text = if (isPremiumActive) {
                                            "Active VIP • Unlimited Chat, Swipes & Themes"
                                        } else {
                                            "Unlimited Chat & Swipes, Visitors, VIP Badge & Ad-Free"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SecondaryText
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (isPremiumActive) ElevatedSurface else PrimaryGold,
                                border = if (isPremiumActive) BorderStroke(1.dp, SecondaryGold) else null
                            ) {
                                Text(
                                    text = if (isPremiumActive) "Active" else "Upgrade",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (isPremiumActive) SecondaryGold else PrimaryBackground,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        OutlinedButton(
                            onClick = onOpenVisitors,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, BorderColor),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = PrimaryText),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("profile_visitors_entry_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Visibility,
                                contentDescription = null,
                                tint = SecondaryGold,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isPremiumActive && visitorsCount > 0) {
                                    "Visitors ($visitorsCount)"
                                } else {
                                    "Visitors"
                                },
                                maxLines = 1
                            )
                            Spacer(modifier = Modifier.width(2.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                contentDescription = null,
                                tint = SecondaryGold,
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        OutlinedButton(
                            onClick = onOpenWhoLikedMe,
                            shape = RoundedCornerShape(14.dp),
                            border = BorderStroke(1.dp, BorderColor),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = PrimaryText),
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .testTag("profile_who_liked_me_entry_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Favorite,
                                contentDescription = null,
                                tint = SecondaryGold,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (isPremiumActive && likesCount > 0) {
                                    "Likes ($likesCount)"
                                } else {
                                    "Who Liked Me"
                                },
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}
