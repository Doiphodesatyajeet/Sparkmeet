package com.example.ui.components

import android.net.Uri
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.UserProfile
import com.example.data.model.resolveAvatarPlaceholder
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import com.example.ui.navigation.SparkRoutes
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.RomanticAccent
import com.example.ui.theme.RoyalGoldColors
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import com.example.ui.theme.SoftGold

@Composable
fun SparkPremiumBadgeChip(
    modifier: Modifier = Modifier,
    label: String = "PREMIUM"
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = PrimaryBackground.copy(alpha = 0.88f),
        border = BorderStroke(1.2.dp, SecondaryGold),
        modifier = modifier.testTag("spark_premium_badge_chip")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = Icons.Default.WorkspacePremium,
                contentDescription = "Premium member badge",
                tint = SecondaryGold,
                modifier = Modifier.size(13.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.ExtraBold,
                color = SoftGold
            )
        }
    }
}

@Composable
fun ProfileAvatar(
    photoUrl: String?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    showOnlineBadge: Boolean = false,
    isOnline: Boolean = false,
    gender: String? = null,
    premiumFrame: PremiumAvatarFrame = PremiumAvatarFrame.CLASSIC_GOLD,
    isPremiumMember: Boolean = false
) {
    val activeFrame = if (isPremiumMember) premiumFrame else PremiumAvatarFrame.CLASSIC_GOLD
    val outerBorderWidth = when (activeFrame) {
        PremiumAvatarFrame.CLASSIC_GOLD -> 1.2.dp
        PremiumAvatarFrame.SOVEREIGN_HALO -> 2.5.dp
        PremiumAvatarFrame.CROWN_CREST -> 3.dp
        PremiumAvatarFrame.CHAMPAGNE_DOUBLE -> 2.5.dp
    }
    val outerBrush = when (activeFrame) {
        PremiumAvatarFrame.CLASSIC_GOLD -> Brush.linearGradient(
            colors = listOf(SecondaryGold.copy(alpha = 0.75f), BorderColor)
        )
        PremiumAvatarFrame.SOVEREIGN_HALO -> Brush.linearGradient(RoyalGoldColors)
        PremiumAvatarFrame.CROWN_CREST -> Brush.sweepGradient(
            colors = listOf(PrimaryGold, SoftGold, SecondaryGold, PrimaryGold)
        )
        PremiumAvatarFrame.CHAMPAGNE_DOUBLE -> Brush.linearGradient(
            colors = listOf(SoftGold, SecondaryGold, PrimaryGold)
        )
    }

    Box(modifier = modifier.size(size)) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(CardBackground)
                .border(
                    width = outerBorderWidth,
                    brush = outerBrush,
                    shape = CircleShape
                )
                .let { base ->
                    if (activeFrame == PremiumAvatarFrame.CHAMPAGNE_DOUBLE || activeFrame == PremiumAvatarFrame.CROWN_CREST) {
                        base
                            .padding(3.dp)
                            .border(1.dp, PrimaryBackground, CircleShape)
                    } else {
                        base
                    }
                }
        ) {
            if (!photoUrl.isNullOrBlank()) {
                AsyncImage(
                    model = photoUrl,
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val fallbackRes = resolveAvatarPlaceholder(gender)
                Image(
                    painter = painterResource(id = fallbackRes),
                    contentDescription = contentDescription,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        if (showOnlineBadge && isOnline) {
            Box(
                modifier = Modifier
                    .size((size * 0.28f).coerceIn(10.dp, 14.dp))
                    .align(Alignment.BottomEnd)
                    .clip(CircleShape)
                    .background(OnlineGreen)
                    .border(2.dp, SecondaryBackground, CircleShape)
            )
        }
    }
}

@Composable
fun SparkPrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    isLoading: Boolean = false,
    icon: ImageVector? = null
) {
    val shape = RoundedCornerShape(16.dp)
    Button(
        onClick = onClick,
        enabled = enabled && !isLoading,
        shape = shape,
        contentPadding = PaddingValues(0.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = PrimaryBackground,
            disabledContainerColor = CardBackground,
            disabledContentColor = SecondaryText
        ),
        modifier = modifier.heightIn(min = 52.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(shape)
                .background(
                    if (enabled && !isLoading) {
                        Brush.horizontalGradient(colors = listOf(PrimaryGold, SecondaryGold, SoftGold))
                    } else {
                        Brush.horizontalGradient(colors = listOf(CardBackground, CardBackground))
                    }
                )
                .padding(horizontal = 18.dp, vertical = 12.dp)
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    color = PrimaryGold,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(20.dp)
                )
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    if (icon != null) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (enabled) PrimaryBackground else SecondaryText,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text(
                        text = text,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        color = if (enabled) PrimaryBackground else SecondaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun InterestChip(
    label: String,
    selected: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val bg by animateColorAsState(
        targetValue = if (selected) {
            PrimaryGold.copy(alpha = 0.22f)
        } else {
            CardBackground
        },
        label = "chip_bg"
    )
    val borderColor = if (selected) SecondaryGold else BorderColor
    val contentColor = if (selected) SoftGold else SecondaryText

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bg,
        border = BorderStroke(1.dp, borderColor),
        modifier = if (onClick != null) {
            Modifier
                .heightIn(min = 38.dp)
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onClick)
        } else {
            Modifier
        }
    ) {
        Text(
            text = label,
            color = contentColor,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

enum class DiscoverSwipeAction {
    PASS,
    LIKE,
    SUPER_LIKE
}

@Composable
fun DiscoverUserCard(
    user: UserProfile,
    isConnected: Boolean,
    isRequestSent: Boolean,
    hasIncomingRequest: Boolean,
    onCardClick: () -> Unit,
    onPrimaryAction: () -> Unit,
    modifier: Modifier = Modifier,
    overridePhotoUri: Uri? = null,
    isLiked: Boolean = false,
    onLikeToggle: (() -> Unit)? = null,
    onSwipeLike: (() -> Unit)? = null,
    onSuperLike: (() -> Unit)? = null,
    onPassClick: (() -> Unit)? = null,
    showConnectAction: Boolean = false,
    enableSwipe: Boolean = false,
    cardHeight: Dp = 492.dp,
    isInteractive: Boolean = true,
    isSwipeExhausted: Boolean = false,
    onSwipeQuotaBlocked: (() -> Unit)? = null,
    onSwipeDecision: ((action: DiscoverSwipeAction, onComplete: (Boolean) -> Unit) -> Unit)? = null,
    onSwipeDecisionWithGate: ((action: DiscoverSwipeAction, exitOrDisposedGate: Deferred<Unit>, onComplete: (Boolean) -> Unit) -> Unit)? = null,
    onExitComplete: ((action: DiscoverSwipeAction) -> Unit)? = null,
    cardTestTag: String = "discover_user_${user.userId}"
) {
    val showDatingDock = !showConnectAction && (onLikeToggle != null || onSuperLike != null || onPassClick != null || onSwipeDecision != null || onSwipeDecisionWithGate != null)
    val resolvedHeight = if (showDatingDock || showConnectAction) cardHeight else (cardHeight - 46.dp).coerceAtLeast(300.dp)
    val density = LocalDensity.current
    val swipeThresholdPx = remember(density) { with(density) { 96.dp.toPx() } }
    val dismissDistancePx = remember(density) { with(density) { 440.dp.toPx() } }
    val offsetX = remember(user.userId) { Animatable(0f) }
    val offsetY = remember(user.userId) { Animatable(0f) }
    val cardAlpha = remember(user.userId) { Animatable(1f) }
    var isSwipeCommitted by remember(user.userId) { mutableStateOf(false) }
    var activeStampAction by remember(user.userId) { mutableStateOf<DiscoverSwipeAction?>(null) }
    var activeExitGate by remember(user.userId) { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val latestPass by rememberUpdatedState(onPassClick)
    val latestSwipeLike by rememberUpdatedState(onSwipeLike ?: onLikeToggle)
    val latestIsLiked by rememberUpdatedState(isLiked)
    val latestIsSwipeExhausted by rememberUpdatedState(isSwipeExhausted)
    val latestQuotaBlocked by rememberUpdatedState(onSwipeQuotaBlocked)
    val latestSwipeDecision by rememberUpdatedState(onSwipeDecision)
    val latestSwipeDecisionWithGate by rememberUpdatedState(onSwipeDecisionWithGate)
    val latestExitComplete by rememberUpdatedState(onExitComplete)
    val hasConfirmedSwipeHandler = latestSwipeDecisionWithGate != null || latestSwipeDecision != null

    DisposableEffect(user.userId) {
        onDispose {
            activeExitGate?.complete(Unit)
            activeExitGate = null
        }
    }

    suspend fun snapCardBack() {
        activeStampAction = null
        cardAlpha.snapTo(1f)
        coroutineScope {
            launch {
                offsetY.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessMedium
                    )
                )
            }
            offsetX.animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium
                )
            )
        }
        isSwipeCommitted = false
    }

    fun dispatchConfirmedSwipe(action: DiscoverSwipeAction) {
        if (!isInteractive || isSwipeCommitted) return
        if (latestIsSwipeExhausted && latestQuotaBlocked != null) {
            latestQuotaBlocked?.invoke()
            coroutineScope.launch { snapCardBack() }
            return
        }
        val gatedDecisionHandler = latestSwipeDecisionWithGate
        val legacyDecisionHandler = latestSwipeDecision
        if (gatedDecisionHandler == null && legacyDecisionHandler == null) return
        isSwipeCommitted = true
        activeStampAction = action
        coroutineScope.launch {
            val exitGate = CompletableDeferred<Unit>()
            activeExitGate = exitGate
            val resultDeferred = CompletableDeferred<Boolean>()
            if (gatedDecisionHandler != null) {
                gatedDecisionHandler.invoke(action, exitGate) { succeeded ->
                    resultDeferred.complete(succeeded)
                }
            } else {
                legacyDecisionHandler?.invoke(action) { succeeded ->
                    resultDeferred.complete(succeeded)
                }
            }
            try {
                coroutineScope {
                    when (action) {
                        DiscoverSwipeAction.PASS -> {
                            launch { cardAlpha.animateTo(0f, tween(210)) }
                            offsetX.animateTo(-dismissDistancePx, tween(220))
                        }
                        DiscoverSwipeAction.LIKE -> {
                            launch { cardAlpha.animateTo(0f, tween(210)) }
                            offsetX.animateTo(dismissDistancePx, tween(220))
                        }
                        DiscoverSwipeAction.SUPER_LIKE -> {
                            launch { offsetY.animateTo(-dismissDistancePx * 0.6f, tween(240)) }
                            launch { cardAlpha.animateTo(0f, tween(220)) }
                            offsetX.animateTo(dismissDistancePx * 0.45f, tween(240))
                        }
                    }
                }
            } finally {
                exitGate.complete(Unit)
                if (activeExitGate === exitGate) {
                    activeExitGate = null
                }
            }
            val succeeded = resultDeferred.await()
            if (succeeded) {
                latestExitComplete?.invoke(action)
            } else {
                snapCardBack()
            }
        }
    }

    // Legacy safety snap-back when confirmed swipe handlers are not wired (standalone UI tests)
    LaunchedEffect(isSwipeCommitted, hasConfirmedSwipeHandler) {
        if (isSwipeCommitted && !hasConfirmedSwipeHandler) {
            delay(360)
            snapCardBack()
        }
    }

    val swipeModifier = if (
        isInteractive &&
        enableSwipe &&
        (onPassClick != null || onLikeToggle != null || onSwipeLike != null || hasConfirmedSwipeHandler)
    ) {
        Modifier
            .offset { IntOffset(offsetX.value.roundToInt(), offsetY.value.roundToInt()) }
            .graphicsLayer {
                rotationZ = (offsetX.value / 32f).coerceIn(-12f, 12f)
                val dragFade = 1f - ((abs(offsetX.value) - swipeThresholdPx * 1.4f).coerceAtLeast(0f) / 700f).coerceIn(0f, 0.45f)
                alpha = (cardAlpha.value * dragFade).coerceIn(0f, 1f)
            }
            .pointerInput(user.userId, enableSwipe, isInteractive) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dragAmount ->
                        if (!isSwipeCommitted) {
                            change.consume()
                            coroutineScope.launch {
                                offsetX.snapTo((offsetX.value + dragAmount).coerceIn(-900f, 900f))
                            }
                        }
                    },
                    onDragCancel = {
                        if (!isSwipeCommitted) {
                            coroutineScope.launch { snapCardBack() }
                        }
                    },
                    onDragEnd = {
                        val currentOffset = offsetX.value
                        if (hasConfirmedSwipeHandler) {
                            when {
                                !isSwipeCommitted && currentOffset <= -swipeThresholdPx -> {
                                    dispatchConfirmedSwipe(DiscoverSwipeAction.PASS)
                                }
                                !isSwipeCommitted && currentOffset >= swipeThresholdPx -> {
                                    dispatchConfirmedSwipe(DiscoverSwipeAction.LIKE)
                                }
                                !isSwipeCommitted -> {
                                    coroutineScope.launch { snapCardBack() }
                                }
                            }
                        } else {
                            coroutineScope.launch {
                                when {
                                    !isSwipeCommitted && currentOffset <= -swipeThresholdPx && latestPass != null -> {
                                        isSwipeCommitted = true
                                        offsetX.animateTo(-dismissDistancePx, animationSpec = tween(170))
                                        latestPass?.invoke()
                                    }
                                    !isSwipeCommitted && currentOffset >= swipeThresholdPx && latestSwipeLike != null -> {
                                        isSwipeCommitted = true
                                        if (!latestIsLiked) {
                                            latestSwipeLike?.invoke()
                                        }
                                        snapCardBack()
                                    }
                                    else -> {
                                        snapCardBack()
                                    }
                                }
                            }
                        }
                    }
                )
            }
    } else {
        Modifier
    }

    val isMemberPremium = user.isPremium || user.premiumStatus
    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = SecondaryBackground),
        border = BorderStroke(if (isMemberPremium) 1.5.dp else 1.dp, if (isMemberPremium) SecondaryGold.copy(alpha = 0.75f) else BorderColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
        modifier = modifier
            .then(swipeModifier)
            .fillMaxWidth()
            .height(resolvedHeight)
            .clip(RoundedCornerShape(26.dp))
            .let { base ->
                if (isInteractive) base.clickable(enabled = !isSwipeCommitted, onClick = onCardClick) else base
            }
            .testTag(cardTestTag)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            val photoModel: Any? = overridePhotoUri ?: user.primaryPhotoUrl.takeIf { it.isNotBlank() }
            if (photoModel != null) {
                AsyncImage(
                    model = photoModel,
                    contentDescription = user.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                val fallbackRes = resolveAvatarPlaceholder(user.gender)
                Image(
                    painter = painterResource(id = fallbackRes),
                    contentDescription = user.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Deep editorial matte vignette from mid-card to bottom
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.25f),
                                Color.Transparent,
                                Color(0xCC080808),
                                PrimaryBackground.copy(alpha = 0.96f)
                            )
                        )
                    )
            )

            // Swipe feedback stamp (LIKE right / PASS left / SUPER LIKE up-right)
            val showSuperStamp = activeStampAction == DiscoverSwipeAction.SUPER_LIKE
            val showDragOrExitStamp = enableSwipe && (abs(offsetX.value) > 24f || activeStampAction != null)
            if (showDragOrExitStamp) {
                val isSuper = showSuperStamp
                val isSwipingRight = activeStampAction == DiscoverSwipeAction.LIKE ||
                    (activeStampAction == null && offsetX.value > 0f)
                val badgeAlpha = if (activeStampAction != null) {
                    1f
                } else {
                    (abs(offsetX.value) / swipeThresholdPx).coerceIn(0.25f, 1f)
                }
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = PrimaryBackground.copy(alpha = 0.88f * badgeAlpha),
                    border = BorderStroke(
                        2.dp,
                        when {
                            isSuper -> PrimaryGold.copy(alpha = badgeAlpha)
                            isSwipingRight -> SecondaryGold.copy(alpha = badgeAlpha)
                            else -> BorderColor.copy(alpha = badgeAlpha)
                        }
                    ),
                    modifier = Modifier
                        .align(
                            when {
                                isSuper -> Alignment.TopCenter
                                isSwipingRight -> Alignment.TopStart
                                else -> Alignment.TopEnd
                            }
                        )
                        .padding(top = 64.dp, start = 20.dp, end = 20.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    ) {
                        Icon(
                            imageVector = when {
                                isSuper -> Icons.Filled.AutoAwesome
                                isSwipingRight -> Icons.Filled.Favorite
                                else -> Icons.Default.Close
                            },
                            contentDescription = null,
                            tint = when {
                                isSuper -> SoftGold
                                isSwipingRight -> Color(0xFFFF6B8B)
                                else -> SecondaryText
                            },
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = when {
                                isSuper -> "SUPER LIKE"
                                isSwipingRight -> "LIKE"
                                else -> "PASS"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.ExtraBold,
                            color = if (isSuper || isSwipingRight) SecondaryGold else PrimaryText
                        )
                    }
                }
            }

            // Top status row (verified / online badge)
            Row(
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .padding(16.dp)
            ) {
                if (user.displayLocation.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = PrimaryBackground.copy(alpha = 0.72f),
                        border = BorderStroke(1.dp, BorderColor)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.LocationOn,
                                contentDescription = null,
                                tint = SecondaryGold,
                                modifier = Modifier.size(13.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text(
                                text = user.displayLocation,
                                style = MaterialTheme.typography.labelSmall,
                                color = PrimaryText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    Spacer(modifier = Modifier.width(1.dp))
                }

                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (isMemberPremium) {
                        SparkPremiumBadgeChip(label = "VIP")
                    }
                    if (user.isVerified) {
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = PrimaryBackground.copy(alpha = 0.78f),
                            border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.6f))
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Verified,
                                    contentDescription = "Verified member",
                                    tint = SecondaryGold,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = "Verified",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = SecondaryGold
                                )
                            }
                        }
                    }
                }
            }

            val contentPadding = if (cardHeight < 430.dp) 16.dp else 20.dp
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(contentPadding)
                    .fillMaxWidth()
            ) {
                val cardHeadline = user.effectiveAge?.let { age ->
                    "${user.displayName}, $age"
                } ?: user.displayName

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = cardHeadline,
                        style = MaterialTheme.typography.headlineMedium,
                        color = PrimaryText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (user.isVerified) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Default.Verified,
                            contentDescription = null,
                            tint = SecondaryGold,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                val subtitleParts = listOfNotNull(
                    user.displayHandle.takeIf { showConnectAction && user.username.isNotBlank() },
                    user.gender.takeIf { it.isNotBlank() },
                    user.occupation.takeIf { it.isNotBlank() }
                ).joinToString(" • ")
                if (subtitleParts.isNotBlank()) {
                    Spacer(modifier = Modifier.height(3.dp))
                    Text(
                        text = subtitleParts,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SecondaryGold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (user.effectiveBio.isNotBlank()) {
                    Spacer(modifier = Modifier.height(if (cardHeight < 430.dp) 4.dp else 6.dp))
                    Text(
                        text = user.effectiveBio,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SecondaryText,
                        maxLines = if (cardHeight < 410.dp) 1 else 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (user.allInterests.isNotEmpty()) {
                    Spacer(modifier = Modifier.height(if (cardHeight < 430.dp) 8.dp else 10.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        user.allInterests.take(3).forEach { tag ->
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = PrimaryBackground.copy(alpha = 0.72f),
                                border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.55f))
                            ) {
                                Text(
                                    text = tag,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = SoftGold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                if (showDatingDock) {
                    Spacer(modifier = Modifier.height(if (cardHeight < 430.dp) 12.dp else 16.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (onPassClick != null || hasConfirmedSwipeHandler) {
                            OutlinedIconButton(
                                onClick = {
                                    if (!isInteractive || isSwipeCommitted) return@OutlinedIconButton
                                    if (hasConfirmedSwipeHandler) {
                                        dispatchConfirmedSwipe(DiscoverSwipeAction.PASS)
                                    } else if (onPassClick != null) {
                                        if (latestIsSwipeExhausted && latestQuotaBlocked != null) {
                                            latestQuotaBlocked?.invoke()
                                        } else {
                                            isSwipeCommitted = true
                                            onPassClick()
                                        }
                                    }
                                },
                                enabled = isInteractive && !isSwipeCommitted,
                                border = BorderStroke(1.dp, BorderColor),
                                colors = IconButtonDefaults.outlinedIconButtonColors(
                                    containerColor = CardBackground.copy(alpha = 0.92f),
                                    contentColor = SecondaryText
                                ),
                                modifier = Modifier
                                    .size(54.dp)
                                    .testTag("discover_pass_${user.userId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Pass ${user.displayName}",
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }

                        if (onLikeToggle != null || hasConfirmedSwipeHandler) {
                            OutlinedIconButton(
                                onClick = {
                                    if (!isInteractive || isSwipeCommitted) return@OutlinedIconButton
                                    if (hasConfirmedSwipeHandler) {
                                        dispatchConfirmedSwipe(DiscoverSwipeAction.LIKE)
                                    } else if (onLikeToggle != null) {
                                        onLikeToggle()
                                    }
                                },
                                enabled = isInteractive && !isSwipeCommitted,
                                border = BorderStroke(1.5.dp, if (isLiked) RomanticAccent else PrimaryGold.copy(alpha = 0.7f)),
                                colors = IconButtonDefaults.outlinedIconButtonColors(
                                    containerColor = if (isLiked) RomanticAccent.copy(alpha = 0.25f) else CardBackground.copy(alpha = 0.92f),
                                    contentColor = if (isLiked) Color(0xFFFF6B8B) else SecondaryGold
                                ),
                                modifier = Modifier
                                    .size(58.dp)
                                    .testTag("discover_like_${user.userId}")
                            ) {
                                Icon(
                                    imageVector = if (isLiked) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                                    contentDescription = if (isLiked) "Unlike ${user.displayName}" else "Like ${user.displayName}",
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }

                        if (onSuperLike != null || hasConfirmedSwipeHandler) {
                            OutlinedIconButton(
                                onClick = {
                                    if (!isInteractive || isSwipeCommitted) return@OutlinedIconButton
                                    if (hasConfirmedSwipeHandler) {
                                        dispatchConfirmedSwipe(DiscoverSwipeAction.SUPER_LIKE)
                                    } else if (onSuperLike != null) {
                                        onSuperLike()
                                    }
                                },
                                enabled = isInteractive && !isSwipeCommitted,
                                border = BorderStroke(1.5.dp, SecondaryGold),
                                colors = IconButtonDefaults.outlinedIconButtonColors(
                                    containerColor = PrimaryGold.copy(alpha = 0.22f),
                                    contentColor = SoftGold
                                ),
                                modifier = Modifier
                                    .size(54.dp)
                                    .testTag("discover_super_like_${user.userId}")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = "Super Like ${user.displayName}",
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                    }
                } else if (showConnectAction) {
                    Spacer(modifier = Modifier.height(14.dp))
                    val buttonText = when {
                        isConnected -> "Message"
                        hasIncomingRequest -> "Accept"
                        isRequestSent -> "Requested"
                        else -> "Connect"
                    }
                    Button(
                        onClick = onPrimaryAction,
                        shape = RoundedCornerShape(16.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (isRequestSent && !isConnected && !hasIncomingRequest) CardBackground else PrimaryGold,
                            contentColor = if (isRequestSent && !isConnected && !hasIncomingRequest) SecondaryGold else PrimaryBackground
                        ),
                        border = if (isRequestSent && !isConnected && !hasIncomingRequest) {
                            BorderStroke(1.dp, PrimaryGold)
                        } else null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("search_connect_${user.userId}")
                    ) {
                        Icon(
                            imageVector = when {
                                isConnected -> Icons.AutoMirrored.Filled.Chat
                                hasIncomingRequest -> Icons.Default.Check
                                isRequestSent -> Icons.Default.Schedule
                                else -> Icons.Default.PersonAdd
                            },
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(buttonText, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun SparkProfileCardSkeleton(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "skeleton_shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(900, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "skeleton_alpha"
    )
    Card(
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = CardBackground),
        border = BorderStroke(1.dp, BorderColor),
        modifier = modifier
            .fillMaxWidth()
            .height(446.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CardBackground.copy(alpha = alpha)),
            contentAlignment = Alignment.Center
        ) {
            SparkMeetBrandedLoadingView(message = "Curating profiles...")
        }
    }
}

@Composable
fun EmptyStateView(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(76.dp)
                .clip(CircleShape)
                .background(CardBackground)
                .border(
                    width = 1.25.dp,
                    brush = Brush.linearGradient(colors = listOf(SecondaryGold, BorderColor)),
                    shape = CircleShape
                )
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SecondaryGold,
                modifier = Modifier.size(34.dp)
            )
        }
        Spacer(modifier = Modifier.height(18.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = PrimaryText,
            textAlign = TextAlign.Center
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = SecondaryText,
            textAlign = TextAlign.Center
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Spacer(modifier = Modifier.height(20.dp))
            SparkPrimaryButton(text = actionLabel, onClick = onAction)
        }
    }
}

@Composable
fun FullScreenImageDialog(
    imageUrl: String,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(PrimaryBackground.copy(alpha = 0.96f))
                .clickable(onClick = onDismiss)
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = "Full size photo",
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .statusBarsPadding()
                    .padding(12.dp)
                    .minimumInteractiveComponentSize()
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close photo",
                    tint = PrimaryText
                )
            }
        }
    }
}

@Composable
fun ReportContentDialog(
    title: String,
    onDismiss: () -> Unit,
    onSubmit: (reason: String, details: String) -> Unit
) {
    val reasons = listOf(
        "Spam or misleading content",
        "Harassment or unkind behavior",
        "Inappropriate photo or text",
        "Fake or impersonation profile"
    )
    var selectedReason by remember { mutableStateOf(reasons.first()) }
    var details by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SecondaryBackground,
        title = { SparkMeetDialogTitle(title = title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                reasons.forEach { reason ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { selectedReason = reason }
                            .padding(vertical = 4.dp)
                    ) {
                        RadioButton(
                            selected = selectedReason == reason,
                            onClick = { selectedReason = reason }
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(reason, style = MaterialTheme.typography.bodyMedium, color = PrimaryText)
                    }
                }
                OutlinedTextField(
                    value = details,
                    onValueChange = { details = it },
                    label = { Text("Additional details (optional)") },
                    maxLines = 3,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onSubmit(selectedReason, details) }) {
                Text("Submit Report", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@Composable
fun SparkBottomBar(
    currentRoute: String?,
    pendingRequestsCount: Int,
    unreadMessagesCount: Int,
    onNavigateTab: (String) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(color = BorderColor, thickness = 1.dp)
        NavigationBar(
            containerColor = SecondaryBackground,
            tonalElevation = 0.dp
        ) {
            val items = listOf(
                Triple(SparkRoutes.DISCOVER, "Discover", Pair(Icons.Filled.Explore, Icons.Outlined.Explore)),
                Triple(SparkRoutes.CONNECTIONS, "Matches", Pair(Icons.Filled.Favorite, Icons.Outlined.FavoriteBorder)),
                Triple(SparkRoutes.MESSAGES, "Messages", Pair(Icons.AutoMirrored.Filled.Chat, Icons.AutoMirrored.Outlined.Chat)),
                Triple(SparkRoutes.PROFILE, "Profile", Pair(Icons.Filled.Person, Icons.Outlined.Person))
            )

            items.forEach { (route, label, icons) ->
                val selected = currentRoute == route
                val badgeCount = when (route) {
                    SparkRoutes.CONNECTIONS -> pendingRequestsCount
                    SparkRoutes.MESSAGES -> unreadMessagesCount
                    else -> 0
                }

                NavigationBarItem(
                    selected = selected,
                    onClick = { onNavigateTab(route) },
                    colors = NavigationBarItemDefaults.colors(
                        selectedIconColor = SecondaryGold,
                        selectedTextColor = SecondaryGold,
                        indicatorColor = PrimaryGold.copy(alpha = 0.18f),
                        unselectedIconColor = SecondaryText,
                        unselectedTextColor = SecondaryText
                    ),
                    icon = {
                        BadgedBox(
                            badge = {
                                if (badgeCount > 0) {
                                    Badge(
                                        containerColor = PrimaryGold,
                                        contentColor = PrimaryBackground
                                    ) {
                                        Text(
                                            text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = if (selected) icons.first else icons.second,
                                contentDescription = label
                            )
                        }
                    },
                    label = {
                        Text(
                            text = label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    modifier = Modifier.testTag("nav_tab_$route")
                )
            }
        }
    }
}
