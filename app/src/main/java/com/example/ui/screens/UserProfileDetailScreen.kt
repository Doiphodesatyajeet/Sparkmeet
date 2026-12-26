package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.FriendRequest
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.data.model.resolveAvatarPlaceholder
import com.example.ui.components.*
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.RomanticAccent
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import com.example.ui.theme.SoftGold

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UserProfileDetailScreen(
    userId: String,
    currentUser: UserProfile,
    loadUser: suspend (String) -> UserProfile?,
    isConnected: Boolean,
    isRequestSent: Boolean,
    incomingRequest: FriendRequest?,
    onBack: () -> Unit,
    onSendRequest: (UserProfile) -> Unit,
    onAcceptRequest: (FriendRequest) -> Unit,
    onCancelRequest: (String) -> Unit,
    onRemoveFriend: (String) -> Unit,
    onOpenChat: (String) -> Unit,
    onBlockUser: (String) -> Unit,
    onReportUser: (String, String, String) -> Unit,
    partnerPresence: UserPresence? = null,
    isProfileLiked: Boolean = false,
    onToggleProfileLike: ((UserProfile) -> Unit)? = null,
    onSuperLike: ((UserProfile) -> Unit)? = null,
    onRecordProfileVisit: ((UserProfile) -> Unit)? = null,
    isSwipeExhausted: Boolean = false,
    onSwipeQuotaBlocked: (() -> Unit)? = null,
    isCurrentUserPremium: Boolean? = null
) {
    var profile by remember(userId) { mutableStateOf<UserProfile?>(null) }
    var isLoading by remember(userId) { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }

    LaunchedEffect(userId) {
        isLoading = true
        val loaded = loadUser(userId)
        profile = loaded
        isLoading = false
        if (loaded != null && loaded.userId.isNotBlank() && loaded.userId != currentUser.userId) {
            onRecordProfileVisit?.invoke(loaded)
        }
    }

    Scaffold(
        containerColor = PrimaryBackground,
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = SecondaryBackground,
                        titleContentColor = PrimaryText,
                        navigationIconContentColor = SecondaryGold,
                        actionIconContentColor = SecondaryGold
                    ),
                    title = { Text(profile?.displayName ?: "Profile") },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    actions = {
                        if (userId != currentUser.userId) {
                            Box {
                                IconButton(
                                    onClick = { menuOpen = true },
                                    modifier = Modifier.minimumInteractiveComponentSize()
                                ) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "More options")
                                }
                                DropdownMenu(
                                    expanded = menuOpen,
                                    onDismissRequest = { menuOpen = false },
                                    containerColor = CardBackground
                                ) {
                                    if (isConnected) {
                                        DropdownMenuItem(
                                            text = { Text("Remove Match", color = PrimaryText) },
                                            leadingIcon = {
                                                Icon(Icons.Outlined.PersonRemove, contentDescription = null, tint = SecondaryGold)
                                            },
                                            onClick = {
                                                menuOpen = false
                                                onRemoveFriend(userId)
                                            }
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text("Report Member", color = PrimaryText) },
                                        leadingIcon = { Icon(Icons.Outlined.Flag, contentDescription = null, tint = SecondaryGold) },
                                        onClick = {
                                            menuOpen = false
                                            showReportDialog = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Block Member", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = {
                                            Icon(Icons.Outlined.Block, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                                        },
                                        onClick = {
                                            menuOpen = false
                                            showBlockDialog = true
                                        }
                                    )
                                }
                            }
                        }
                    }
                )
                HorizontalDivider(color = BorderColor, thickness = 1.dp)
            }
        },
        modifier = Modifier.testTag("user_detail_screen")
    ) { innerPadding ->
        if (isLoading) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .background(PrimaryBackground)
                    .padding(innerPadding)
            ) {
                SparkMeetBrandedLoadingView(message = "Loading profile...")
            }
        } else {
            val member = profile ?: UserProfile(userId = userId, name = "SparkMeet Member")
            val showPresence = isConnected || userId == currentUser.userId
            val isMemberOnline = showPresence && (partnerPresence?.isOnline == true)

            val isMemberPremium = if (userId == currentUser.userId && isCurrentUserPremium != null) {
                isCurrentUserPremium
            } else {
                member.isPremium || member.premiumStatus
            }
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .background(PrimaryBackground)
                    .padding(innerPadding)
            ) {
                item {
                    Card(
                        shape = RoundedCornerShape(26.dp),
                        colors = CardDefaults.cardColors(containerColor = CardBackground),
                        border = BorderStroke(
                            width = if (isMemberPremium) 1.5.dp else 1.dp,
                            color = if (isMemberPremium) SecondaryGold.copy(alpha = 0.8f) else BorderColor
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            // Full-width hero portrait / Golden Avatar
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(320.dp)
                            ) {
                                val photo = member.primaryPhotoUrl.takeIf { it.isNotBlank() }
                                if (photo != null) {
                                    AsyncImage(
                                        model = photo,
                                        contentDescription = member.displayName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    Image(
                                        painter = painterResource(id = resolveAvatarPlaceholder(member.gender)),
                                        contentDescription = member.displayName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .background(
                                            Brush.verticalGradient(
                                                colors = listOf(
                                                    Color.Transparent,
                                                    PrimaryBackground.copy(alpha = 0.88f)
                                                ),
                                                startY = 260f
                                            )
                                        )
                                )
                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(20.dp)
                                ) {
                                    val headline = member.effectiveAge?.let { age ->
                                        "${member.displayName}, $age"
                                    } ?: member.displayName
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = headline,
                                            style = MaterialTheme.typography.headlineMedium,
                                            color = PrimaryText,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        if (member.isVerified) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            Icon(
                                                imageVector = Icons.Default.Verified,
                                                contentDescription = "Verified",
                                                tint = SecondaryGold,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                        if (isMemberPremium) {
                                            Spacer(modifier = Modifier.width(8.dp))
                                            SparkPremiumBadgeChip(label = "VIP")
                                        }
                                    }
                                    val sub = listOfNotNull(
                                        member.displayHandle,
                                        member.displayLocation.takeIf { it.isNotBlank() }
                                    ).joinToString(" • ")
                                    Text(
                                        text = sub,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = SecondaryGold
                                    )
                                    if (showPresence) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(
                                            text = stringResource(
                                                if (isMemberOnline) R.string.chat_status_online else R.string.chat_status_offline
                                            ),
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (isMemberOnline) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isMemberOnline) OnlineGreen else SecondaryText,
                                            modifier = Modifier.testTag("user_detail_presence_status")
                                        )
                                    }
                                }
                            }

                            Column(
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.padding(20.dp)
                            ) {
                                if (member.effectiveBio.isNotBlank()) {
                                    Text(
                                        text = member.effectiveBio,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = PrimaryText
                                    )
                                }

                                if (member.gender.isNotBlank() || member.occupation.isNotBlank() || member.education.isNotBlank()) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        if (member.gender.isNotBlank()) {
                                            Text(
                                                text = "Identity: ${member.gender}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = SecondaryText
                                            )
                                        }
                                        if (member.occupation.isNotBlank()) {
                                            Text(
                                                text = "Work: ${member.occupation}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = SecondaryText
                                            )
                                        }
                                        if (member.education.isNotBlank()) {
                                            Text(
                                                text = "Study: ${member.education}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = SecondaryText
                                            )
                                        }
                                    }
                                }

                                if (member.allInterests.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        member.allInterests.forEach { InterestChip(label = it, selected = true) }
                                    }
                                }

                                if (userId != currentUser.userId) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        when {
                                            isConnected -> {
                                                SparkPrimaryButton(
                                                    text = "Message",
                                                    icon = Icons.AutoMirrored.Filled.Chat,
                                                    onClick = { onOpenChat(userId) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            incomingRequest != null -> {
                                                SparkPrimaryButton(
                                                    text = "Accept Match",
                                                    icon = Icons.Default.Check,
                                                    onClick = { onAcceptRequest(incomingRequest) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                            isRequestSent -> {
                                                OutlinedButton(
                                                    onClick = { onCancelRequest("${currentUser.userId}_$userId") },
                                                    shape = RoundedCornerShape(16.dp),
                                                    border = BorderStroke(1.dp, PrimaryGold),
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryGold),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .heightIn(min = 50.dp)
                                                ) {
                                                    Text("Cancel Request", fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                            else -> {
                                                SparkPrimaryButton(
                                                    text = "Connect",
                                                    icon = Icons.Default.PersonAdd,
                                                    onClick = { onSendRequest(member) },
                                                    modifier = Modifier.weight(1f)
                                                )
                                            }
                                        }

                                        if (onToggleProfileLike != null) {
                                            if (isProfileLiked) {
                                                FilledTonalButton(
                                                    onClick = { onToggleProfileLike(member) },
                                                    shape = RoundedCornerShape(16.dp),
                                                    colors = ButtonDefaults.filledTonalButtonColors(
                                                        containerColor = RomanticAccent.copy(alpha = 0.25f),
                                                        contentColor = Color(0xFFFF6B8B)
                                                    ),
                                                    modifier = Modifier
                                                        .heightIn(min = 50.dp)
                                                        .testTag("user_detail_like_profile_button")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Favorite,
                                                        contentDescription = "Unlike profile",
                                                        tint = Color(0xFFFF6B8B),
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Liked", fontWeight = FontWeight.Bold)
                                                }
                                            } else {
                                                OutlinedButton(
                                                    onClick = {
                                                        if (isSwipeExhausted && onSwipeQuotaBlocked != null) {
                                                            onSwipeQuotaBlocked()
                                                        } else {
                                                            onToggleProfileLike(member)
                                                        }
                                                    },
                                                    shape = RoundedCornerShape(16.dp),
                                                    border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.65f)),
                                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryGold),
                                                    modifier = Modifier
                                                        .heightIn(min = 50.dp)
                                                        .testTag("user_detail_like_profile_button")
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Outlined.FavoriteBorder,
                                                        contentDescription = "Like profile",
                                                        modifier = Modifier.size(18.dp)
                                                    )
                                                    Spacer(modifier = Modifier.width(6.dp))
                                                    Text("Like", fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }

                                        if (onSuperLike != null && !isConnected) {
                                            OutlinedIconButton(
                                                onClick = {
                                                    if (isSwipeExhausted && onSwipeQuotaBlocked != null) {
                                                        onSwipeQuotaBlocked()
                                                    } else {
                                                        onSuperLike(member)
                                                    }
                                                },
                                                border = BorderStroke(1.dp, SecondaryGold),
                                                colors = IconButtonDefaults.outlinedIconButtonColors(
                                                    containerColor = PrimaryGold.copy(alpha = 0.2f),
                                                    contentColor = SoftGold
                                                ),
                                                modifier = Modifier
                                                    .size(50.dp)
                                                    .testTag("user_detail_super_like_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.AutoAwesome,
                                                    contentDescription = "Super Like ${member.displayName}"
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
        }
    }

    if (showReportDialog) {
        ReportContentDialog(
            title = "Report Member",
            onDismiss = { showReportDialog = false },
            onSubmit = { reason, details ->
                onReportUser(userId, reason, details)
                showReportDialog = false
            }
        )
    }

    if (showBlockDialog) {
        AlertDialog(
            onDismissRequest = { showBlockDialog = false },
            containerColor = SecondaryBackground,
            title = { SparkMeetDialogTitle(title = "Block Member?") },
            text = { Text("They will no longer see your profile or send you messages or match requests.", color = SecondaryText) },
            confirmButton = {
                Button(
                    onClick = {
                        showBlockDialog = false
                        onBlockUser(userId)
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text("Block")
                }
            },
            dismissButton = {
                TextButton(onClick = { showBlockDialog = false }) { Text("Cancel") }
            }
        )
    }
}
