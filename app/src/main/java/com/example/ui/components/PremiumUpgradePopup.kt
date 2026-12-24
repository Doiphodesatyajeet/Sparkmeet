package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AllInclusive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WorkspacePremium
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.data.model.LimitPopupTrigger
import com.example.data.model.MonetizationLimits
import com.example.data.model.PremiumPlanDuration
import com.example.data.model.PremiumPlanOption
import com.example.data.model.RewardedVerificationState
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

@Composable
fun PremiumUpgradePopup(
    trigger: LimitPopupTrigger,
    planOptions: List<PremiumPlanOption>,
    isPremiumActive: Boolean = false,
    isUpgradeBusy: Boolean = false,
    isRewardedAdBusy: Boolean = false,
    rewardedVerificationState: RewardedVerificationState = RewardedVerificationState.Idle,
    onUpgrade: (PremiumPlanDuration) -> Unit,
    onWatchRewardedAd: (() -> Unit)? = null,
    onRecheckPendingReward: (() -> Unit)? = null,
    onViewAllPlans: () -> Unit = {},
    onDismiss: () -> Unit
) {
    if (isPremiumActive) return

    var selectedPlan by remember { mutableStateOf(PremiumPlanDuration.QUARTERLY) }
    val selectedOption = planOptions.firstOrNull { it.plan == selectedPlan }

    val headline = when (trigger) {
        LimitPopupTrigger.CHAT -> "Daily Chat Limit Reached"
        LimitPopupTrigger.SWIPE -> "Daily Swipe Limit Reached"
    }
    val subheadline = when (trigger) {
        LimitPopupTrigger.CHAT ->
            "You've used today's ${MonetizationLimits.FREE_DAILY_MESSAGE_LIMIT} free messages. Upgrade to Premium for unlimited messaging or watch a short ad for +${MonetizationLimits.REWARD_AD_BONUS_AMOUNT} messages."
        LimitPopupTrigger.SWIPE ->
            "You've used today's ${MonetizationLimits.FREE_DAILY_SWIPE_LIMIT} free swipes. Upgrade to Premium for unlimited swiping or watch a short ad for +${MonetizationLimits.REWARD_AD_BONUS_AMOUNT} swipes."
    }
    val watchAdLabel = when (trigger) {
        LimitPopupTrigger.CHAT -> "Watch Ad & Get +${MonetizationLimits.REWARD_AD_BONUS_AMOUNT} Messages"
        LimitPopupTrigger.SWIPE -> "Watch Ad & Get +${MonetizationLimits.REWARD_AD_BONUS_AMOUNT} Swipes"
    }

    Dialog(
        onDismissRequest = { if (!isUpgradeBusy && !isRewardedAdBusy) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(containerColor = SecondaryBackground),
            border = BorderStroke(1.5.dp, SecondaryGold.copy(alpha = 0.85f)),
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .testTag("premium_upgrade_popup")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                // Luxury Black & Gold Header
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.linearGradient(DarkObsidianColors))
                        .padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 18.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(CircleShape)
                                        .background(Brush.linearGradient(RoyalGoldColors))
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.WorkspacePremium,
                                        contentDescription = null,
                                        tint = PrimaryBackground,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    text = "SPARKMEET VIP",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = SoftGold
                                )
                            }
                            IconButton(
                                onClick = onDismiss,
                                enabled = !isUpgradeBusy && !isRewardedAdBusy,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("limit_popup_close_icon")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Dismiss upgrade popup",
                                    tint = SecondaryGold
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold,
                            color = PrimaryText,
                            modifier = Modifier.testTag("limit_popup_title")
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = subheadline,
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText
                        )
                    }
                }

                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(18.dp)
                ) {
                    // Real Premium benefits summary
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = CardBackground,
                        border = BorderStroke(1.dp, BorderColor),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(14.dp)
                        ) {
                            PopupBenefitItem(
                                icon = Icons.Default.AllInclusive,
                                text = "Unlimited daily chat messages & profile swipes"
                            )
                            PopupBenefitItem(
                                icon = Icons.Default.Visibility,
                                text = "Unlock Profile Visitors & Who Liked Me"
                            )
                            PopupBenefitItem(
                                icon = Icons.Default.AutoAwesome,
                                text = "VIP Premium Badge, Themes, Frames & Profile Decorations"
                            )
                            PopupBenefitItem(
                                icon = Icons.Default.Block,
                                text = "100% Ad-Free dating across the entire app"
                            )
                        }
                    }

                    // Real Google Play plans
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        planOptions.forEach { option ->
                            val selected = option.plan == selectedPlan
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = if (selected) ElevatedSurface else CardBackground,
                                border = BorderStroke(
                                    width = if (selected) 1.75.dp else 1.dp,
                                    color = if (selected) SecondaryGold else BorderColor
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(16.dp))
                                    .clickable { selectedPlan = option.plan }
                                    .testTag("limit_popup_plan_${option.plan.name.lowercase()}")
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp)
                                ) {
                                    Text(
                                        text = option.plan.title,
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = if (selected) SoftGold else PrimaryText,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Text(
                                        text = option.formattedPrice,
                                        style = if (option.isPriceUnavailable) {
                                            MaterialTheme.typography.labelMedium
                                        } else {
                                            MaterialTheme.typography.titleMedium
                                        },
                                        fontWeight = FontWeight.ExtraBold,
                                        color = if (option.isPriceUnavailable) SecondaryText else SecondaryGold,
                                        textAlign = TextAlign.Center
                                    )
                                    if (option.billingPeriodLabel.isNotBlank()) {
                                        Text(
                                            text = option.billingPeriodLabel,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SecondaryText,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    if (selected) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = "Selected plan",
                                            tint = SecondaryGold,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Primary Upgrade CTA
                    val upgradeCtaText = if (selectedOption != null && selectedOption.hasDisplayablePrice) {
                        "Upgrade Now • ${selectedOption.formattedPrice}"
                    } else {
                        "Upgrade Now"
                    }
                    SparkPrimaryButton(
                        text = upgradeCtaText,
                        icon = Icons.Default.WorkspacePremium,
                        isLoading = isUpgradeBusy,
                        enabled = !isRewardedAdBusy,
                        onClick = { onUpgrade(selectedPlan) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("limit_popup_upgrade_button")
                    )

                    // Secondary Rewarded Ad CTA (Free users only)
                    if (onWatchRewardedAd != null) {
                        val isPendingAutoRecheck =
                            rewardedVerificationState is RewardedVerificationState.PendingRetry
                        val isVerificationFailed =
                            rewardedVerificationState is RewardedVerificationState.Failed
                        val canRecheckExisting = when (rewardedVerificationState) {
                            is RewardedVerificationState.PendingRetry -> true
                            is RewardedVerificationState.Failed -> rewardedVerificationState.canRecheckSession
                            else -> false
                        }
                        val statusMessage = when (rewardedVerificationState) {
                            is RewardedVerificationState.PendingRetry -> rewardedVerificationState.message
                            is RewardedVerificationState.Failed -> rewardedVerificationState.message
                            else -> null
                        }

                        if (!statusMessage.isNullOrBlank()) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = CardBackground,
                                border = BorderStroke(
                                    1.dp,
                                    if (isPendingAutoRecheck) SecondaryGold.copy(alpha = 0.65f) else BorderColor
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("limit_popup_reward_status_banner")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                ) {
                                    if (isPendingAutoRecheck &&
                                        (rewardedVerificationState as? RewardedVerificationState.PendingRetry)?.isAutoRechecking == true
                                    ) {
                                        CircularProgressIndicator(
                                            color = SecondaryGold,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                    Text(
                                        text = statusMessage,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (isVerificationFailed) SoftGold else SecondaryText,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }

                        val effectiveButtonLabel = when {
                            canRecheckExisting && onRecheckPendingReward != null -> "Retry Verification"
                            else -> watchAdLabel
                        }

                        OutlinedButton(
                            onClick = {
                                if (canRecheckExisting && onRecheckPendingReward != null) {
                                    onRecheckPendingReward()
                                } else {
                                    onWatchRewardedAd()
                                }
                            },
                            enabled = !isUpgradeBusy && !isRewardedAdBusy,
                            shape = RoundedCornerShape(16.dp),
                            border = BorderStroke(1.25.dp, PrimaryGold.copy(alpha = 0.75f)),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = PrimaryGold.copy(alpha = 0.1f),
                                contentColor = SoftGold
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("limit_popup_watch_ad_button")
                        ) {
                            if (isRewardedAdBusy) {
                                CircularProgressIndicator(
                                    color = SecondaryGold,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                val busyLabel =
                                    if (rewardedVerificationState is RewardedVerificationState.AdLoadingOrShowing) {
                                        "Loading ad..."
                                    } else {
                                        "Verifying reward..."
                                    }
                                Text(busyLabel, fontWeight = FontWeight.SemiBold)
                            } else {
                                Icon(
                                    imageVector = Icons.Default.PlayCircle,
                                    contentDescription = null,
                                    tint = SecondaryGold,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = effectiveButtonLabel,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TextButton(
                            onClick = onViewAllPlans,
                            enabled = !isUpgradeBusy && !isRewardedAdBusy,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("limit_popup_view_plans_button")
                        ) {
                            Text("Compare Plans", color = SecondaryGold, fontWeight = FontWeight.Medium)
                        }
                        TextButton(
                            onClick = onDismiss,
                            enabled = !isUpgradeBusy && !isRewardedAdBusy,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("limit_popup_dismiss_button")
                        ) {
                            Text(
                                text = "Maybe Later",
                                color = SecondaryText,
                                textAlign = TextAlign.End
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PopupBenefitItem(
    icon: ImageVector,
    text: String
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = SecondaryGold,
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = PrimaryText,
            modifier = Modifier.weight(1f)
        )
    }
}
