package com.example.ui.screens

import android.text.format.DateUtils
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ads.NativeAdCardView
import com.example.config.DevNoticeUiState
import com.example.data.model.Post
import com.example.data.model.PostComment
import com.example.data.model.UserProfile
import com.example.ui.components.*

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeFeedScreen(
    currentUser: UserProfile,
    posts: List<Post>,
    comments: List<PostComment>,
    isLoading: Boolean,
    unreadNotificationsCount: Int,
    devNoticeState: DevNoticeUiState,
    onDismissDevNotice: () -> Unit,
    onOpenNotifications: () -> Unit,
    onOpenCreatePost: () -> Unit,
    onOpenUserDetail: (String) -> Unit,
    onToggleLike: (Post) -> Unit,
    onOpenComments: (Post) -> Unit,
    onAddComment: (Post, String) -> Unit,
    onDeletePost: (Post) -> Unit,
    onReportPost: (Post, String, String) -> Unit
) {
    var activeCommentPost by remember { mutableStateOf<Post?>(null) }
    var commentDraft by remember { mutableStateOf("") }
    var zoomImageUrl by remember { mutableStateOf<String?>(null) }
    var reportTargetPost by remember { mutableStateOf<Post?>(null) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("home_feed_screen")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Top App Bar
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
            ) {
                SparkMeetWordmark(
                    badgeSize = 36.dp,
                    fontSize = 22.sp,
                    subtitle = "Community Feed"
                )

                IconButton(
                    onClick = onOpenNotifications,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("home_notifications_button")
                ) {
                    BadgedBox(
                        badge = {
                            if (unreadNotificationsCount > 0) {
                                Badge {
                                    Text(if (unreadNotificationsCount > 99) "99+" else unreadNotificationsCount.toString())
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Notifications,
                            contentDescription = "Notifications",
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            DevNoticeBanner(
                state = devNoticeState,
                onDismiss = onDismissDevNotice
            )

            if (isLoading && posts.isEmpty()) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.fillMaxSize()
                ) {
                    SparkMeetBrandedLoadingView(message = "Loading community feed...")
                }
            } else if (posts.isEmpty()) {
                EmptyStateView(
                    icon = Icons.Outlined.DynamicFeed,
                    title = "No posts yet",
                    subtitle = "Be the first to share a photo or thought with the Matang Connect community!",
                    actionLabel = "Create First Post",
                    onAction = onOpenCreatePost,
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(
                        items = posts,
                        key = { _, item -> item.postId }
                    ) { index, post ->
                        Column(modifier = Modifier.widthIn(max = 600.dp)) {
                            PostCard(
                                post = post,
                                isOwnPost = post.authorId == currentUser.userId,
                                onAuthorClick = {
                                    if (post.authorId.isNotBlank()) onOpenUserDetail(post.authorId)
                                },
                                onLikeClick = { onToggleLike(post) },
                                onCommentClick = {
                                    activeCommentPost = post
                                    onOpenComments(post)
                                },
                                onImageClick = { url -> zoomImageUrl = url },
                                onDeleteClick = { onDeletePost(post) },
                                onReportClick = { reportTargetPost = post }
                            )

                            if (!currentUser.isPremium && (index == 2 || (index > 2 && index % 6 == 0))) {
                                Spacer(modifier = Modifier.height(10.dp))
                                NativeAdCardView(isPremium = currentUser.isPremium)
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = onOpenCreatePost,
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(18.dp)
                .testTag("fab_create_post")
        ) {
            Icon(Icons.Default.Add, contentDescription = "Create post")
        }
    }

    val commentPost = activeCommentPost
    if (commentPost != null) {
        ModalBottomSheet(
            onDismissRequest = {
                activeCommentPost = null
                commentDraft = ""
            },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Comments",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(12.dp))

                if (comments.isEmpty()) {
                    Text(
                        text = "No comments yet. Start the conversation!",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp)
                    )
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                    ) {
                        itemsIndexed(comments, key = { _, c -> c.commentId }) { _, c ->
                            Row(
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ProfileAvatar(
                                    photoUrl = c.authorPhotoUrl,
                                    contentDescription = c.authorName,
                                    size = 34.dp
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = c.authorName,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        val rel = if (c.createdAt > 0L) {
                                            DateUtils.getRelativeTimeSpanString(
                                                c.createdAt,
                                                System.currentTimeMillis(),
                                                DateUtils.MINUTE_IN_MILLIS
                                            ).toString()
                                        } else ""
                                        Text(
                                            text = rel,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        text = c.text,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    OutlinedTextField(
                        value = commentDraft,
                        onValueChange = { commentDraft = it },
                        placeholder = { Text("Write a friendly comment...") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(
                        onClick = {
                            if (commentDraft.isNotBlank()) {
                                onAddComment(commentPost, commentDraft)
                                commentDraft = ""
                            }
                        },
                        modifier = Modifier.minimumInteractiveComponentSize()
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = "Send comment",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }

    zoomImageUrl?.let { url ->
        FullScreenImageDialog(imageUrl = url, onDismiss = { zoomImageUrl = null })
    }

    reportTargetPost?.let { post ->
        ReportContentDialog(
            title = "Report Post",
            onDismiss = { reportTargetPost = null },
            onSubmit = { reason, details ->
                onReportPost(post, reason, details)
                reportTargetPost = null
            }
        )
    }
}
