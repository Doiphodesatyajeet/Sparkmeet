package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.model.FriendRequest
import com.example.data.model.Post
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.ui.components.*
import com.example.ui.theme.OnlineGreen

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UserProfileDetailScreen(
    userId: String,
    currentUser: UserProfile,
    allPosts: List<Post>,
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
    onToggleLike: (Post) -> Unit,
    partnerPresence: UserPresence? = null,
    isProfileLiked: Boolean = false,
    onToggleProfileLike: ((UserProfile) -> Unit)? = null,
    onRecordProfileVisit: ((UserProfile) -> Unit)? = null
) {
    var profile by remember(userId) { mutableStateOf<UserProfile?>(null) }
    var isLoading by remember(userId) { mutableStateOf(true) }
    var menuOpen by remember { mutableStateOf(false) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }
    var zoomUrl by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(userId) {
        isLoading = true
        val loaded = loadUser(userId)
        profile = loaded
        isLoading = false
        if (loaded != null && loaded.userId.isNotBlank() && loaded.userId != currentUser.userId) {
            onRecordProfileVisit?.invoke(loaded)
        }
    }

    val userPosts = remember(allPosts, userId) {
        allPosts.filter { it.authorId == userId }
    }

    Scaffold(
        topBar = {
            TopAppBar(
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
                            DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                if (isConnected) {
                                    DropdownMenuItem(
                                        text = { Text("Remove Friend") },
                                        leadingIcon = { Icon(Icons.Outlined.PersonRemove, contentDescription = null) },
                                        onClick = {
                                            menuOpen = false
                                            onRemoveFriend(userId)
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text("Report Member") },
                                    leadingIcon = { Icon(Icons.Outlined.Flag, contentDescription = null) },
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
        },
        modifier = Modifier.testTag("user_detail_screen")
    ) { innerPadding ->
        if (isLoading) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                SparkMeetBrandedLoadingView(message = "Loading profile...")
            }
        } else {
            val member = profile ?: UserProfile(userId = userId, name = "Matang Connect Member")
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                item {
                    Card(
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(20.dp)
                        ) {
                            val showPresence = isConnected || userId == currentUser.userId
                            val isMemberOnline = showPresence && (partnerPresence?.isOnline == true)
                            ProfileAvatar(
                                photoUrl = member.primaryPhotoUrl,
                                contentDescription = member.displayName,
                                size = 96.dp,
                                showOnlineBadge = showPresence,
                                isOnline = isMemberOnline
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = member.displayName,
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = listOfNotNull(
                                    member.displayHandle,
                                    member.displayLocation.takeIf { it.isNotBlank() }
                                ).joinToString(" • "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (showPresence) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = stringResource(
                                        if (isMemberOnline) R.string.chat_status_online else R.string.chat_status_offline
                                    ),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isMemberOnline) FontWeight.Medium else FontWeight.Normal,
                                    color = if (isMemberOnline) OnlineGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.testTag("user_detail_presence_status")
                                )
                            }

                            if (member.effectiveBio.isNotBlank()) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = member.effectiveBio,
                                    style = MaterialTheme.typography.bodyLarge
                                )
                            }

                            if (member.occupation.isNotBlank() || member.education.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    if (member.occupation.isNotBlank()) {
                                        Text(
                                            text = "Work: ${member.occupation}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    if (member.education.isNotBlank()) {
                                        Text(
                                            text = "Study: ${member.education}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (member.allInterests.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(14.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    member.allInterests.forEach { InterestChip(label = it) }
                                }
                            }

                            if (userId != currentUser.userId) {
                                Spacer(modifier = Modifier.height(18.dp))
                                Row(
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
                                                text = "Accept Request",
                                                icon = Icons.Default.Check,
                                                onClick = { onAcceptRequest(incomingRequest) },
                                                modifier = Modifier.weight(1f)
                                            )
                                        }
                                        isRequestSent -> {
                                            OutlinedButton(
                                                onClick = { onCancelRequest("${currentUser.userId}_$userId") },
                                                shape = RoundedCornerShape(14.dp),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .heightIn(min = 48.dp)
                                            ) {
                                                Text("Cancel Request")
                                            }
                                        }
                                        else -> {
                                            SparkPrimaryButton(
                                                text = "Add Friend",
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
                                                modifier = Modifier
                                                    .heightIn(min = 50.dp)
                                                    .testTag("user_detail_like_profile_button")
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Favorite,
                                                    contentDescription = "Unlike profile",
                                                    tint = MaterialTheme.colorScheme.primary,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Spacer(modifier = Modifier.width(6.dp))
                                                Text("Liked")
                                            }
                                        } else {
                                            OutlinedButton(
                                                onClick = { onToggleProfileLike(member) },
                                                shape = RoundedCornerShape(16.dp),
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
                                                Text("Like")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (userPosts.isNotEmpty()) {
                    item {
                        Text(
                            text = "Posts",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .widthIn(max = 600.dp)
                                .padding(top = 4.dp)
                        )
                    }
                    items(userPosts, key = { it.postId }) { post ->
                        PostCard(
                            post = post,
                            isOwnPost = post.authorId == currentUser.userId,
                            onAuthorClick = {},
                            onLikeClick = { onToggleLike(post) },
                            onCommentClick = {},
                            onImageClick = { url -> zoomUrl = url },
                            onDeleteClick = {},
                            onReportClick = { showReportDialog = true },
                            modifier = Modifier.widthIn(max = 600.dp)
                        )
                    }
                }
            }
        }
    }

    zoomUrl?.let { url ->
        FullScreenImageDialog(imageUrl = url, onDismiss = { zoomUrl = null })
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
            title = { SparkMeetDialogTitle(title = "Block Member?") },
            text = { Text("They will no longer see your posts or send you messages or friend requests.") },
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
