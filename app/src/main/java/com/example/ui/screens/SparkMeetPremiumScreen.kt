package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WorkspacePremium
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.model.PremiumAvatarFrame
import com.example.data.model.PremiumEntitlementState
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumPlanOption
import com.example.data.model.PremiumProfileDecoration
import com.example.data.model.PremiumThemeStyle
import com.example.data.model.PurchaseFlowState
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.components.SparkPrimaryButton
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.DarkObsidianColors
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.OnlineGreen
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import com.example.ui.theme.SoftGold
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SparkMeetPremiumScreen(
    entitlement: PremiumEntitlementState,
    planOptions: List<PremiumPlanOption>,
    purchaseState: PurchaseFlowState,
    onBack: () -> Unit,
    onSubscribe: (PremiumPlanDuration) -> Unit,
    onRestorePurchases: () -> Unit,
    onOpenVisitors: () -> Unit,
    onOpenWhoLikedMe: () -> Unit,
    onDismissFeedback: () -> Unit,
    selectedThemeStyle: PremiumThemeStyle = PremiumThemeStyle.OBSIDIAN_GOLD,
    selectedAvatarFrame: PremiumAvatarFrame = PremiumAvatarFrame.CLASSIC_GOLD,
    selectedProfileDecoration: PremiumProfileDecoration = PremiumProfileDecoration.STANDARD,
    onSelectThemeStyle: (PremiumThemeStyle) -> Unit = {},
    onSelectAvatarFrame: (PremiumAvatarFrame) -> Unit = {},
    onSelectProfileDecoration: (PremiumProfileDecoration) -> Unit = {}
) {
    var selectedPlan by remember { mutableStateOf(PremiumPlanDuration.QUARTERLY) }
    val isActive = entitlement.isActive
    val isBusy = purchaseState is PurchaseFlowState.Processing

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
                    title = { Text("SparkMeet Premium", fontWeight = FontWeight.Bold) },
                    navigationIcon = {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("premium_back_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
                HorizontalDivider(color = BorderColor, thickness = 1.dp)
            }
        },
        modifier = Modifier.testTag("sparkmeet_premium_screen")
    ) { innerPadding ->
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .background(PrimaryBackground)
                .padding(innerPadding)
                .testTag("sparkmeet_premium_list")
        ) {
            item {
                Card(
                    shape = RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = CardBackground),
                    border = BorderStroke(1.25.dp, SecondaryGold.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 600.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Brush.linearGradient(colors = DarkObsidianColors))
                            .padding(22.dp)
                    ) {
                        Column(horizontalAlignment = Alignment.Start) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    SparkMeetLogoBadge(size = 42.dp, contentDescription = "SparkMeet")
                                    Spacer(modifier = Modifier.width(12.dp))
                                    Column {
                                        Text(
                                            text = "SparkMeet Premium",
                                            style = MaterialTheme.typography.titleLarge,
                                            color = SecondaryGold,
                                            fontWeight = FontWeight.Bold
                                        )
                                        Text(
                                            text = "Luxury Dating • Real Connections",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = SecondaryText
                                        )
                                    }
                                }
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = PrimaryGold,
                                    contentColor = PrimaryBackground
                                ) {
                                    Text(
                                        text = if (isActive) "ACTIVE" else "VIP",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = PrimaryBackground,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = if (isActive) {
                                    "Your VIP membership is active. Enjoy unlimited chat, unlimited swipes, Profile Visitors, Who Liked Me, exclusive themes & frames, and an ad-free experience."
                                } else {
                                    "Unlock unlimited daily chat & swipes, see Profile Visitors & Who Liked Me, customize your VIP badge & themes, and browse ad-free."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = PrimaryText.copy(alpha = 0.92f)
                            )

                            if (isActive && entitlement.premiumExpiryDateMs > 0L) {
                                Spacer(modifier = Modifier.height(12.dp))
                                val expiryLabel = remember(entitlement.premiumExpiryDateMs) {
                                    SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                                        .format(Date(entitlement.premiumExpiryDateMs))
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = ElevatedSurface,
                                    border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.5f))
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Verified,
                                            contentDescription = null,
                                            tint = SecondaryGold,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "Valid through $expiryLabel",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = SoftGold,
                                            fontWeight = FontWeight.SemiBold,
                                            modifier = Modifier.testTag("premium_active_expiry")
                                        )
                                    }
                                }
                            } else if (entitlement.isExpired) {
                                Spacer(modifier = Modifier.height(12.dp))
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = ElevatedSurface,
                                    border = BorderStroke(1.dp, BorderColor)
                                ) {
                                    Text(
                                        text = "Your previous subscription has expired. Renew below to regain VIP access.",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = SecondaryGold,
                                        modifier = Modifier
                                            .padding(horizontal = 12.dp, vertical = 8.dp)
                                            .testTag("premium_expired_notice")
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (purchaseState !is PurchaseFlowState.Idle && purchaseState !is PurchaseFlowState.Processing) {
                item {
                    val (bgColor, textColor, msg) = when (purchaseState) {
                        is PurchaseFlowState.Success -> Triple(
                            OnlineGreen.copy(alpha = 0.14f),
                            OnlineGreen,
                            purchaseState.message
                        )
                        is PurchaseFlowState.Pending -> Triple(
                            CardBackground,
                            SecondaryGold,
                            purchaseState.message
                        )
                        is PurchaseFlowState.Error -> Triple(
                            MaterialTheme.colorScheme.errorContainer,
                            MaterialTheme.colorScheme.onErrorContainer,
                            purchaseState.message
                        )
                        else -> Triple(
                            CardBackground,
                            SecondaryText,
                            ""
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = bgColor,
                        border = BorderStroke(1.dp, textColor.copy(alpha = 0.45f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .testTag("premium_purchase_feedback")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodyMedium,
                                color = textColor,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(onClick = onDismissFeedback) {
                                Text("OK", color = textColor, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }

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
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier.padding(18.dp)
                    ) {
                        Text(
                            text = "Included VIP Benefits",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = SecondaryGold
                        )
                        PremiumBenefitRow(
                            icon = Icons.Default.AllInclusive,
                            title = "Unlimited Chat & Swipes",
                            subtitle = "Remove the 20/day message and 50/day swipe limits for free users."
                        )
                        PremiumBenefitRow(
                            icon = Icons.Default.Visibility,
                            title = "Profile Visitors",
                            subtitle = "See members who viewed your profile with exact visit times.",
                            actionLabel = if (isActive) "Open" else null,
                            onActionClick = onOpenVisitors
                        )
                        PremiumBenefitRow(
                            icon = Icons.Default.Favorite,
                            title = "Who Liked Me",
                            subtitle = "View everyone who liked your profile so you can match faster.",
                            actionLabel = if (isActive) "Open" else null,
                            onActionClick = onOpenWhoLikedMe
                        )
                        PremiumBenefitRow(
                            icon = Icons.Default.AutoAwesome,
                            title = "VIP Badge, Themes, Frames & Decorations",
                            subtitle = "Stand out with Royal Gold badges, custom themes, halo frames & profile crests."
                        )
                        PremiumBenefitRow(
                            icon = Icons.Default.WorkspacePremium,
                            title = "100% Ad-Free Experience",
                            subtitle = "No banner, native, interstitial, app-open, or rewarded ads anywhere."
                        )
                    }
                }
            }

            item {
                PremiumCustomizationCard(
                    isActive = isActive,
                    selectedThemeStyle = selectedThemeStyle,
                    selectedAvatarFrame = selectedAvatarFrame,
                    selectedProfileDecoration = selectedProfileDecoration,
                    onSelectThemeStyle = onSelectThemeStyle,
                    onSelectAvatarFrame = onSelectAvatarFrame,
                    onSelectProfileDecoration = onSelectProfileDecoration
                )
            }

            if (!isActive) {
                item {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                    ) {
                        Text(
                            text = "Choose Your Plan",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = PrimaryText,
                            modifier = Modifier.padding(horizontal = 4.dp)
                        )
                        planOptions.forEach { option ->
                            val isSelected = selectedPlan == option.plan
                            PlanOptionCard(
                                option = option,
                                selected = isSelected,
                                onClick = { selectedPlan = option.plan }
                            )
                        }
                    }
                }

                item {
                    val chosen = planOptions.firstOrNull { it.plan == selectedPlan }
                    val subscribeCtaText = if (chosen != null && chosen.hasDisplayablePrice) {
                        "Subscribe • ${chosen.formattedPrice}"
                    } else {
                        "Subscribe via Google Play"
                    }
                    Column(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                    ) {
                        SparkPrimaryButton(
                            text = subscribeCtaText,
                            icon = Icons.Default.WorkspacePremium,
                            isLoading = isBusy,
                            onClick = { onSubscribe(selectedPlan) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("premium_subscribe_button")
                        )

                        OutlinedButton(
                            onClick = onRestorePurchases,
                            enabled = !isBusy,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.dp, BorderColor),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryGold),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("premium_restore_button")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Restore,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Restore Purchases", fontWeight = FontWeight.SemiBold)
                        }

                        Text(
                            text = "Subscriptions are verified and billed securely via Google Play.",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                item {
                    OutlinedButton(
                        onClick = onRestorePurchases,
                        enabled = !isBusy,
                        shape = RoundedCornerShape(16.dp),
                        border = BorderStroke(1.dp, BorderColor),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = SecondaryGold),
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 600.dp)
                            .heightIn(min = 48.dp)
                            .testTag("premium_restore_button")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Restore,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Refresh Subscription Status", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}

@Composable
private fun PremiumBenefitRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onActionClick: (() -> Unit)? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(42.dp)
                .clip(CircleShape)
                .background(ElevatedSurface)
                .border(1.dp, PrimaryGold.copy(alpha = 0.5f), CircleShape)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = SecondaryGold,
                modifier = Modifier.size(20.dp)
            )
        }
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = PrimaryText
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText
            )
        }
        if (!actionLabel.isNullOrBlank() && onActionClick != null) {
            TextButton(
                onClick = onActionClick,
                modifier = Modifier.minimumInteractiveComponentSize()
            ) {
                Text(actionLabel, color = SecondaryGold, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun PlanOptionCard(
    option: PremiumPlanOption,
    selected: Boolean,
    onClick: () -> Unit
) {
    val borderColor = if (selected) SecondaryGold else BorderColor
    val containerColor = if (selected) ElevatedSurface else CardBackground

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(if (selected) 1.75.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag("premium_plan_${option.plan.name.lowercase()}")
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = option.plan.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = PrimaryText
                    )
                    option.plan.badgeText?.let { badge ->
                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = PrimaryGold
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                color = PrimaryBackground,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = option.plan.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = option.formattedPrice,
                        style = if (option.isPriceUnavailable) {
                            MaterialTheme.typography.titleSmall
                        } else {
                            MaterialTheme.typography.titleLarge
                        },
                        fontWeight = FontWeight.Bold,
                        color = if (option.isPriceUnavailable) SecondaryText else SecondaryGold
                    )
                    if (option.billingPeriodLabel.isNotBlank()) {
                        Text(
                            text = option.billingPeriodLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = SecondaryText
                        )
                    }
                }
                Spacer(modifier = Modifier.width(10.dp))
                Icon(
                    imageVector = if (selected) Icons.Default.CheckCircle else Icons.Default.WorkspacePremium,
                    contentDescription = if (selected) "Selected plan" else "Select plan",
                    tint = if (selected) SecondaryGold else BorderColor,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}

@Composable
fun PremiumFeatureGateCard(
    title: String,
    description: String,
    isExpired: Boolean,
    onUpgradeClick: () -> Unit,
    onRestoreClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .background(PrimaryBackground)
            .padding(20.dp)
            .testTag("premium_feature_gate")
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = CardBackground),
            border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.55f)),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(24.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(72.dp)
                        .clip(CircleShape)
                        .background(ElevatedSurface)
                        .border(1.25.dp, SecondaryGold, CircleShape)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = SecondaryGold,
                        modifier = Modifier.size(34.dp)
                    )
                }
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = PrimaryText,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (isExpired) {
                        "Your VIP subscription has expired. Renew your plan to unlock $title."
                    } else {
                        description
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = SecondaryText,
                    textAlign = TextAlign.Center
                )
                Spacer(modifier = Modifier.height(20.dp))
                SparkPrimaryButton(
                    text = if (isExpired) "Renew SparkMeet Premium" else "Upgrade to SparkMeet Premium",
                    icon = Icons.Default.WorkspacePremium,
                    onClick = onUpgradeClick,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("gate_upgrade_button")
                )
                Spacer(modifier = Modifier.height(10.dp))
                TextButton(
                    onClick = onRestoreClick,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("gate_restore_button")
                ) {
                    Text("Restore Purchases", color = SecondaryGold, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PremiumCustomizationCard(
    isActive: Boolean,
    selectedThemeStyle: PremiumThemeStyle,
    selectedAvatarFrame: PremiumAvatarFrame,
    selectedProfileDecoration: PremiumProfileDecoration,
    onSelectThemeStyle: (PremiumThemeStyle) -> Unit,
    onSelectAvatarFrame: (PremiumAvatarFrame) -> Unit,
    onSelectProfileDecoration: (PremiumProfileDecoration) -> Unit
) {
    Card(
        shape = RoundedCornerShape(22.dp),
        colors = CardDefaults.cardColors(containerColor = CardBackground),
        border = BorderStroke(1.dp, if (isActive) SecondaryGold.copy(alpha = 0.65f) else BorderColor),
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 600.dp)
            .testTag("premium_customization_section")
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(18.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Palette,
                        contentDescription = null,
                        tint = SecondaryGold,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "VIP Style Studio",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryGold
                    )
                }
                if (!isActive) {
                    Text(
                        text = "Premium Only",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryText
                    )
                }
            }

            if (!isActive) {
                Text(
                    text = "Preview exclusive themes, avatar halo frames, and Royal Crest decorations. Active subscribers customize live and revert to Classic automatically if expired.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText
                )
            }

            Text(
                text = "App Theme",
                style = MaterialTheme.typography.labelLarge,
                color = PrimaryText,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PremiumThemeStyle.entries.forEach { style ->
                    val effectiveSelected = if (isActive) {
                        selectedThemeStyle == style
                    } else {
                        style == PremiumThemeStyle.OBSIDIAN_GOLD
                    }
                    FilterChip(
                        selected = effectiveSelected,
                        enabled = isActive || !style.isPremiumOnly,
                        onClick = { onSelectThemeStyle(style) },
                        label = { Text(style.label) },
                        leadingIcon = if (!isActive && style.isPremiumOnly) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Locked",
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PrimaryGold.copy(alpha = 0.22f),
                            selectedLabelColor = SoftGold
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("theme_option_${style.name.lowercase()}")
                    )
                }
            }

            Text(
                text = "Avatar Frame",
                style = MaterialTheme.typography.labelLarge,
                color = PrimaryText,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PremiumAvatarFrame.entries.forEach { frame ->
                    val effectiveSelected = if (isActive) {
                        selectedAvatarFrame == frame
                    } else {
                        frame == PremiumAvatarFrame.CLASSIC_GOLD
                    }
                    FilterChip(
                        selected = effectiveSelected,
                        enabled = isActive || !frame.isPremiumOnly,
                        onClick = { onSelectAvatarFrame(frame) },
                        label = { Text(frame.label) },
                        leadingIcon = if (!isActive && frame.isPremiumOnly) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Locked",
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PrimaryGold.copy(alpha = 0.22f),
                            selectedLabelColor = SoftGold
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("frame_option_${frame.name.lowercase()}")
                    )
                }
            }

            Text(
                text = "Profile Decoration",
                style = MaterialTheme.typography.labelLarge,
                color = PrimaryText,
                fontWeight = FontWeight.SemiBold
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PremiumProfileDecoration.entries.forEach { deco ->
                    val effectiveSelected = if (isActive) {
                        selectedProfileDecoration == deco
                    } else {
                        deco == PremiumProfileDecoration.STANDARD
                    }
                    FilterChip(
                        selected = effectiveSelected,
                        enabled = isActive || !deco.isPremiumOnly,
                        onClick = { onSelectProfileDecoration(deco) },
                        label = { Text(deco.label) },
                        leadingIcon = if (!isActive && deco.isPremiumOnly) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Lock,
                                    contentDescription = "Locked",
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        } else null,
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = PrimaryGold.copy(alpha = 0.22f),
                            selectedLabelColor = SoftGold
                        ),
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("decoration_option_${deco.name.lowercase()}")
                    )
                }
            }
        }
    }
}

