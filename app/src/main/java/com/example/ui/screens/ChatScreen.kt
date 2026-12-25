package com.example.ui.screens

import android.net.Uri
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.ChatMessage
import com.example.data.model.MessageType
import com.example.data.model.UserPresence
import com.example.data.model.UserProfile
import com.example.ui.components.FullScreenImageDialog
import com.example.ui.components.ProfileAvatar
import com.example.ui.components.ReportContentDialog
import com.example.ui.components.SparkMeetDialogTitle
import com.example.ui.components.SparkPremiumBadgeChip
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import com.example.ui.theme.SoftGold
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ChatScreen(
    partnerId: String,
    currentUser: UserProfile,
    partner: UserProfile?,
    messages: List<ChatMessage>,
    isPartnerTyping: Boolean,
    isSendingMedia: Boolean,
    onOpenChat: () -> Unit,
    onCloseChat: () -> Unit,
    onBack: () -> Unit,
    onOpenPartnerProfile: (String) -> Unit,
    onSendText: (String) -> Unit,
    onSendImage: (Uri) -> Unit,
    onTypingChanged: (Boolean) -> Unit,
    onUnsendMessage: (String) -> Unit,
    onDeleteForMe: (String) -> Unit,
    onBlockUser: () -> Unit,
    onReportUser: (String, String) -> Unit,
    partnerPresence: UserPresence = UserPresence(isOnline = partner?.isOnline == true),
    onDraftChanged: (String) -> Unit = { onTypingChanged(it.isNotBlank()) },
    isPremium: Boolean = false,
    remainingMessages: Int? = null,
    onUpgradePrompt: (() -> Unit)? = null,
    isSendingText: Boolean = false,
    onSendTextWithResult: ((text: String, onSuccess: () -> Unit) -> Unit)? = null
) {
    var draft by remember(partnerId) { mutableStateOf("") }
    var menuOpen by remember { mutableStateOf(false) }
    var selectedMsgForMenu by remember { mutableStateOf<ChatMessage?>(null) }
    var zoomUrl by remember { mutableStateOf<String?>(null) }
    var showReportDialog by remember { mutableStateOf(false) }
    var showBlockDialog by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) onSendImage(uri)
    }

    DisposableEffect(partnerId, currentUser.userId) {
        if (currentUser.userId.isNotBlank() && partnerId.isNotBlank()) {
            onOpenChat()
            onDispose { onCloseChat() }
        } else {
            onDispose { }
        }
    }

    var hasScrolledInitially by remember(partnerId) { mutableStateOf(false) }
    var viewportHeight by remember(partnerId) { mutableIntStateOf(0) }
    var previousViewportHeight by remember(partnerId) { mutableIntStateOf(0) }
    var isPinnedToBottom by remember(partnerId) { mutableStateOf(true) }

    val latestMessages by rememberUpdatedState(messages)
    val latestCurrentUserId by rememberUpdatedState(currentUser.userId)

    LaunchedEffect(listState, partnerId) {
        snapshotFlow {
            val info = listState.layoutInfo
            val total = info.totalItemsCount
            val lastVisible = info.visibleItemsInfo.lastOrNull()
            val nearBottom = !listState.canScrollForward || (
                total > 0 &&
                    lastVisible != null &&
                    lastVisible.index == total - 1 &&
                    (lastVisible.offset + lastVisible.size - info.viewportEndOffset) <= 120
                )
            listState.isScrollInProgress to nearBottom
        }.collect { (isUserScrolling, nearBottom) ->
            if (hasScrolledInitially && isUserScrolling) {
                isPinnedToBottom = nearBottom
            }
        }
    }

    LaunchedEffect(listState, partnerId) {
        snapshotFlow { viewportHeight }
            .collect { currentHeight ->
                if (currentHeight > 0) {
                    val prev = previousViewportHeight
                    val currentMessages = latestMessages
                    if (prev > 0 && currentHeight < prev && isPinnedToBottom && currentMessages.isNotEmpty()) {
                        withFrameNanos { }
                        val info = listState.layoutInfo
                        val lastVisible = info.visibleItemsInfo.lastOrNull()
                        val lastIndex = currentMessages.lastIndex
                        val lastFullyVisible = lastVisible != null &&
                            lastVisible.index == lastIndex &&
                            (lastVisible.offset + lastVisible.size) <= info.viewportEndOffset
                        if (!lastFullyVisible) {
                            listState.scrollToItem(lastIndex)
                            withFrameNanos { }
                        }
                    }
                    previousViewportHeight = currentHeight
                }
            }
    }

    LaunchedEffect(partnerId, messages.size, messages.lastOrNull()?.messageId) {
        if (messages.isEmpty()) return@LaunchedEffect
        val lastIndex = messages.lastIndex
        withFrameNanos { }
        if (!hasScrolledInitially) {
            listState.scrollToItem(lastIndex)
            hasScrolledInitially = true
            isPinnedToBottom = true
        } else if (isPinnedToBottom || messages.lastOrNull()?.senderId == latestCurrentUserId) {
            listState.animateScrollToItem(lastIndex)
            isPinnedToBottom = true
        }
    }

    Scaffold(
        containerColor = PrimaryBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Column {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = SecondaryBackground,
                        titleContentColor = PrimaryText,
                        navigationIconContentColor = SecondaryGold,
                        actionIconContentColor = SecondaryGold
                    ),
                    modifier = Modifier.testTag("chat_topbar"),
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onOpenPartnerProfile(partnerId) }
                        ) {
                            ProfileAvatar(
                                photoUrl = partner?.primaryPhotoUrl,
                                contentDescription = partner?.displayName ?: "Match",
                                size = 40.dp,
                                showOnlineBadge = true,
                                isOnline = partnerPresence.isOnline,
                                gender = partner?.gender
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = partner?.displayName ?: "SparkMeet Match",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = PrimaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier
                                            .weight(1f, fill = false)
                                            .testTag("chat_partner_name")
                                    )
                                    if (partner?.isPremium == true || partner?.premiumStatus == true) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        SparkPremiumBadgeChip(label = "VIP")
                                    }
                                }
                                val statusText = when {
                                    isPartnerTyping -> stringResource(R.string.chat_status_typing)
                                    partnerPresence.isOnline -> stringResource(R.string.chat_status_online)
                                    else -> stringResource(R.string.chat_status_offline)
                                }
                                val statusColor = when {
                                    isPartnerTyping -> SecondaryGold
                                    partnerPresence.isOnline -> OnlineGreen
                                    else -> SecondaryText
                                }
                                Text(
                                    text = statusText,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (isPartnerTyping || partnerPresence.isOnline) {
                                        FontWeight.SemiBold
                                    } else {
                                        FontWeight.Normal
                                    },
                                    color = statusColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.testTag("chat_partner_status")
                                )
                            }
                        }
                    },
                    actions = {
                        Box {
                            IconButton(
                                onClick = { menuOpen = true },
                                modifier = Modifier.minimumInteractiveComponentSize()
                            ) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Chat options")
                            }
                            DropdownMenu(
                                expanded = menuOpen,
                                onDismissRequest = { menuOpen = false },
                                containerColor = CardBackground
                            ) {
                                DropdownMenuItem(
                                    text = { Text("View Profile", color = PrimaryText) },
                                    onClick = {
                                        menuOpen = false
                                        onOpenPartnerProfile(partnerId)
                                    }
                                )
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
                )
                HorizontalDivider(color = BorderColor, thickness = 1.dp)
            }
        },
        modifier = Modifier.testTag("chat_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(PrimaryBackground)
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
        ) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clipToBounds()
                    .onSizeChanged { viewportHeight = it.height }
                    .testTag("chat_message_list")
            ) {
                itemsIndexed(
                    items = messages,
                    key = { index, msg -> msg.messageId.ifBlank { "msg_${index}_${msg.timestamp}" } }
                ) { _, msg ->
                    val isMine = msg.senderId == currentUser.userId
                    Row(
                        horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("chat_message_item_${msg.messageId}")
                    ) {
                        Surface(
                            shape = RoundedCornerShape(
                                topStart = 20.dp,
                                topEnd = 20.dp,
                                bottomStart = if (isMine) 20.dp else 4.dp,
                                bottomEnd = if (isMine) 4.dp else 20.dp
                            ),
                            color = if (isMine) PrimaryGold else CardBackground,
                            border = if (isMine) null else BorderStroke(1.dp, BorderColor),
                            modifier = Modifier
                                .widthIn(max = 290.dp)
                                .combinedClickable(
                                    onClick = {
                                        if (!msg.isUnsent && !msg.mediaUrl.isNullOrBlank()) {
                                            zoomUrl = msg.mediaUrl
                                        }
                                    },
                                    onLongClick = { selectedMsgForMenu = msg }
                                )
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                if (!msg.isUnsent && msg.type == MessageType.IMAGE && !msg.mediaUrl.isNullOrBlank()) {
                                    AsyncImage(
                                        model = msg.mediaUrl,
                                        contentDescription = "Shared photo",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(190.dp)
                                            .clip(RoundedCornerShape(12.dp))
                                    )
                                    if (msg.messageText.isNotBlank() && msg.messageText != "Sent a photo") {
                                        Spacer(modifier = Modifier.height(6.dp))
                                    }
                                }

                                if (msg.isUnsent || msg.type == MessageType.TEXT || (msg.messageText.isNotBlank() && msg.messageText != "Sent a photo")) {
                                    Text(
                                        text = if (msg.isUnsent) "This message was unsent" else msg.messageText,
                                        color = if (isMine) PrimaryBackground else PrimaryText,
                                        fontStyle = if (msg.isUnsent) FontStyle.Italic else FontStyle.Normal,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (isMine) FontWeight.Medium else FontWeight.Normal,
                                        modifier = Modifier.testTag("chat_message_text_${msg.messageId}")
                                    )
                                }

                                Spacer(modifier = Modifier.height(4.dp))
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.End,
                                    modifier = Modifier.align(Alignment.End)
                                ) {
                                    val timeLabel = remember(msg.timestamp) {
                                        if (msg.timestamp > 0L) {
                                            DateFormat.format("h:mm a", Date(msg.timestamp)).toString()
                                        } else ""
                                    }
                                    Text(
                                        text = timeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = (if (isMine) PrimaryBackground else SecondaryText).copy(alpha = 0.78f),
                                        modifier = Modifier.testTag("chat_message_time_${msg.messageId}")
                                    )
                                    if (isMine && !msg.isUnsent) {
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Icon(
                                            imageVector = Icons.Default.DoneAll,
                                            contentDescription = if (msg.isRead) "Read" else "Sent",
                                            tint = if (msg.isRead) {
                                                PrimaryBackground
                                            } else {
                                                PrimaryBackground.copy(alpha = 0.58f)
                                            },
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (isSendingMedia) {
                LinearProgressIndicator(
                    color = SecondaryGold,
                    trackColor = CardBackground,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            Surface(
                tonalElevation = 0.dp,
                color = SecondaryBackground,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("chat_composer_bar")
            ) {
                Column {
                    HorizontalDivider(color = BorderColor, thickness = 1.dp)
                    if (!isPremium && remainingMessages != null) {
                        val isOutOfMessages = remainingMessages <= 0
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(CardBackground)
                                .let { base ->
                                    if (onUpgradePrompt != null) {
                                        base.clickable(onClick = onUpgradePrompt)
                                    } else base
                                }
                                .padding(horizontal = 14.dp, vertical = 6.dp)
                                .testTag("chat_quota_badge")
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.WorkspacePremium,
                                    contentDescription = null,
                                    tint = SecondaryGold,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = if (isOutOfMessages) {
                                        "Daily message limit reached (0 left)"
                                    } else {
                                        "$remainingMessages free messages left today"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (isOutOfMessages) SoftGold else SecondaryText
                                )
                            }
                            if (onUpgradePrompt != null) {
                                Text(
                                    text = if (isOutOfMessages) "Unlock" else "Unlimited",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = SecondaryGold
                                )
                            }
                        }
                        HorizontalDivider(color = BorderColor.copy(alpha = 0.6f), thickness = 1.dp)
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .windowInsetsPadding(
                                WindowInsets.ime
                                    .union(WindowInsets.navigationBars)
                                    .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)
                            )
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("chat_composer_row")
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        ) {
                            IconButton(
                                onClick = {
                                    photoPicker.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                enabled = !isSendingMedia,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("chat_attach_photo")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Image,
                                    contentDescription = "Send photo",
                                    tint = SecondaryGold
                                )
                            }

                            OutlinedTextField(
                                value = draft,
                                onValueChange = {
                                    draft = it
                                    onDraftChanged(it)
                                },
                                placeholder = { Text("Message...", color = SecondaryText) },
                                maxLines = 4,
                                shape = RoundedCornerShape(22.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = CardBackground,
                                    unfocusedContainerColor = CardBackground,
                                    focusedBorderColor = SecondaryGold,
                                    unfocusedBorderColor = BorderColor,
                                    focusedTextColor = PrimaryText,
                                    unfocusedTextColor = PrimaryText
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("chat_message_input")
                            )

                            Spacer(modifier = Modifier.width(6.dp))

                            FilledIconButton(
                                onClick = {
                                    val text = draft.trim()
                                    if (text.isNotEmpty() && !isSendingText) {
                                        if (onSendTextWithResult != null) {
                                            onSendTextWithResult(text) {
                                                if (draft.trim() == text) {
                                                    draft = ""
                                                    onDraftChanged("")
                                                }
                                            }
                                        } else {
                                            onSendText(text)
                                            draft = ""
                                            onDraftChanged("")
                                        }
                                    }
                                },
                                enabled = draft.isNotBlank() && !isSendingText,
                                colors = IconButtonDefaults.filledIconButtonColors(
                                    containerColor = PrimaryGold,
                                    contentColor = PrimaryBackground,
                                    disabledContainerColor = CardBackground,
                                    disabledContentColor = SecondaryText
                                ),
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("chat_send_button")
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send")
                            }
                        }
                    }
                }
            }
        }
    }

    selectedMsgForMenu?.let { msg ->
        AlertDialog(
            onDismissRequest = { selectedMsgForMenu = null },
            containerColor = SecondaryBackground,
            title = { SparkMeetDialogTitle(title = "Message Options") },
            text = {
                Column {
                    if (msg.senderId == currentUser.userId && !msg.isUnsent) {
                        TextButton(
                            onClick = {
                                onUnsendMessage(msg.messageId)
                                selectedMsgForMenu = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Unsend for everyone", color = SecondaryGold)
                        }
                    }
                    TextButton(
                        onClick = {
                            onDeleteForMe(msg.messageId)
                            selectedMsgForMenu = null
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Delete for me", color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedMsgForMenu = null }) { Text("Close") }
            }
        )
    }

    zoomUrl?.let { url ->
        FullScreenImageDialog(imageUrl = url, onDismiss = { zoomUrl = null })
    }

    if (showReportDialog) {
        ReportContentDialog(
            title = "Report Member",
            onDismiss = { showReportDialog = false },
            onSubmit = { reason, details ->
                onReportUser(reason, details)
                showReportDialog = false
            }
        )
    }

    if (showBlockDialog) {
        AlertDialog(
            onDismissRequest = { showBlockDialog = false },
            containerColor = SecondaryBackground,
            title = { SparkMeetDialogTitle(title = "Block ${partner?.displayName ?: "Member"}?") },
            text = { Text("You will no longer receive messages or match requests from them.", color = SecondaryText) },
            confirmButton = {
                Button(
                    onClick = {
                        showBlockDialog = false
                        onBlockUser()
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
