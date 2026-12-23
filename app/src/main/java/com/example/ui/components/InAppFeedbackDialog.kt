package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Feedback
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.BuildConfig
import com.example.data.model.FeedbackCategory
import com.example.data.model.FeedbackLimits
import com.example.data.model.InAppFeedbackSubmissionState
import com.example.data.repository.SafetyRepository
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
import java.util.UUID

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InAppFeedbackDialog(
    submissionState: InAppFeedbackSubmissionState,
    initialCategory: FeedbackCategory = FeedbackCategory.GENERAL_FEEDBACK,
    appVersionName: String = BuildConfig.VERSION_NAME,
    appVersionCode: Int = BuildConfig.VERSION_CODE,
    onSubmit: (category: FeedbackCategory, message: String, clientSubmissionId: String) -> Unit,
    onDismiss: () -> Unit,
    onClearState: () -> Unit = {}
) {
    var selectedCategory by remember(initialCategory) { mutableStateOf(initialCategory) }
    var message by remember { mutableStateOf("") }
    var localValidationError by remember { mutableStateOf<String?>(null) }
    var clientSubmissionId by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var lastAttemptSignature by remember { mutableStateOf<Pair<FeedbackCategory, String>?>(null) }

    val isSubmitting = submissionState is InAppFeedbackSubmissionState.Submitting
    val trimmedLength = message.trim().length

    Dialog(
        onDismissRequest = { if (!isSubmitting) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(containerColor = SecondaryBackground),
            border = BorderStroke(1.5.dp, SecondaryGold.copy(alpha = 0.8f)),
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .fillMaxWidth()
                .widthIn(max = 560.dp)
                .testTag("in_app_feedback_dialog")
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.linearGradient(DarkObsidianColors))
                        .padding(start = 20.dp, end = 8.dp, top = 14.dp, bottom = 14.dp)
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
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Brush.linearGradient(RoyalGoldColors))
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Feedback,
                                    contentDescription = null,
                                    tint = PrimaryBackground,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "Send Feedback",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = PrimaryText
                                )
                                Text(
                                    text = "Submitted directly inside SparkMeet",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SecondaryGold
                                )
                            }
                        }
                        IconButton(
                            onClick = { if (!isSubmitting) onDismiss() },
                            enabled = !isSubmitting,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("feedback_close_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close feedback dialog",
                                tint = SecondaryText
                            )
                        }
                    }
                }

                HorizontalDivider(color = BorderColor, thickness = 1.dp)

                if (submissionState is InAppFeedbackSubmissionState.Success) {
                    val receipt = submissionState.receipt
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp)
                            .testTag("feedback_success_view")
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(56.dp)
                                .clip(CircleShape)
                                .background(PrimaryGold.copy(alpha = 0.16f))
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Feedback confirmed",
                                tint = SecondaryGold,
                                modifier = Modifier.size(34.dp)
                            )
                        }
                        Text(
                            text = "Thank You for Your Feedback",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = PrimaryText,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Your ${receipt.category.label.lowercase()} submission has been received and logged with our safety and product team.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = SecondaryText,
                            textAlign = TextAlign.Center
                        )
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = CardBackground,
                            border = BorderStroke(1.dp, BorderColor),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(12.dp)
                            ) {
                                Text(
                                    text = "Reference ID: ${receipt.feedbackId}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = SoftGold,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.testTag("feedback_reference_id")
                                )
                                Text(
                                    text = "Category: ${receipt.category.label}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SecondaryText
                                )
                            }
                        }
                        Button(
                            onClick = {
                                message = ""
                                localValidationError = null
                                lastAttemptSignature = null
                                clientSubmissionId = UUID.randomUUID().toString()
                                onClearState()
                                onDismiss()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = PrimaryGold,
                                contentColor = PrimaryBackground
                            ),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag("feedback_done_button")
                        ) {
                            Text("Done", fontWeight = FontWeight.Bold)
                        }
                    }
                } else {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(20.dp)
                    ) {
                        Text(
                            text = "Choose a Category",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = SecondaryGold
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            FeedbackCategory.entries.forEach { category ->
                                val selected = selectedCategory == category
                                FilterChip(
                                    selected = selected,
                                    enabled = !isSubmitting,
                                    onClick = {
                                        if (selectedCategory != category) {
                                            selectedCategory = category
                                            val currentSignature = category to message.trim()
                                            if (lastAttemptSignature != null && lastAttemptSignature != currentSignature) {
                                                clientSubmissionId = UUID.randomUUID().toString()
                                                lastAttemptSignature = null
                                            }
                                        }
                                        localValidationError = null
                                        if (submissionState is InAppFeedbackSubmissionState.Error) {
                                            onClearState()
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = category.label,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                                        )
                                    },
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = PrimaryGold.copy(alpha = 0.22f),
                                        selectedLabelColor = SoftGold,
                                        containerColor = ElevatedSurface,
                                        labelColor = SecondaryText
                                    ),
                                    border = FilterChipDefaults.filterChipBorder(
                                        enabled = !isSubmitting,
                                        selected = selected,
                                        borderColor = BorderColor,
                                        selectedBorderColor = SecondaryGold
                                    ),
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("feedback_category_${category.apiValue}")
                                )
                            }
                        }

                        Text(
                            text = selectedCategory.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText
                        )

                        OutlinedTextField(
                            value = message,
                            onValueChange = { updated ->
                                if (updated.length <= FeedbackLimits.MAX_MESSAGE_LENGTH + 50) {
                                    message = updated
                                    val currentSignature = selectedCategory to updated.trim()
                                    if (lastAttemptSignature != null && lastAttemptSignature != currentSignature) {
                                        clientSubmissionId = UUID.randomUUID().toString()
                                        lastAttemptSignature = null
                                    }
                                    localValidationError = null
                                    if (submissionState is InAppFeedbackSubmissionState.Error) {
                                        onClearState()
                                    }
                                }
                            },
                            enabled = !isSubmitting,
                            label = { Text("Your Feedback or Safety Report") },
                            placeholder = {
                                Text(
                                    "Describe the issue, child safety concern, or suggestion (${FeedbackLimits.MIN_MESSAGE_LENGTH}–${FeedbackLimits.MAX_MESSAGE_LENGTH} characters)..."
                                )
                            },
                            minLines = 4,
                            maxLines = 7,
                            isError = localValidationError != null,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = SecondaryGold,
                                unfocusedBorderColor = BorderColor,
                                focusedLabelColor = SecondaryGold,
                                unfocusedLabelColor = SecondaryText,
                                focusedTextColor = PrimaryText,
                                unfocusedTextColor = PrimaryText,
                                cursorColor = SecondaryGold
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("feedback_message_input")
                        )

                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "App v$appVersionName ($appVersionCode)",
                                style = MaterialTheme.typography.labelSmall,
                                color = SecondaryText,
                                modifier = Modifier.testTag("feedback_version_info")
                            )
                            Text(
                                text = "$trimmedLength / ${FeedbackLimits.MAX_MESSAGE_LENGTH}",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (trimmedLength > FeedbackLimits.MAX_MESSAGE_LENGTH) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    SecondaryText
                                },
                                modifier = Modifier.testTag("feedback_char_count")
                            )
                        }

                        if (localValidationError != null) {
                            Text(
                                text = localValidationError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.testTag("feedback_validation_error")
                            )
                        }

                        if (submissionState is InAppFeedbackSubmissionState.Error) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("feedback_error_banner")
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.padding(12.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.ErrorOutline,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.error,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = submissionState.message,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = PrimaryText
                                    )
                                }
                            }
                        }

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            OutlinedButton(
                                onClick = { if (!isSubmitting) onDismiss() },
                                enabled = !isSubmitting,
                                border = BorderStroke(1.dp, BorderColor),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("feedback_cancel_button")
                            ) {
                                Text("Cancel", color = SecondaryText)
                            }
                            Button(
                                onClick = {
                                    val error = SafetyRepository.validateFeedbackMessage(message)
                                    if (error != null) {
                                        localValidationError = error
                                    } else {
                                        localValidationError = null
                                        val cleanMessage = message.trim()
                                        val currentSignature = selectedCategory to cleanMessage
                                        val priorSignature = lastAttemptSignature
                                        if (priorSignature != null && priorSignature != currentSignature) {
                                            clientSubmissionId = UUID.randomUUID().toString()
                                        }
                                        lastAttemptSignature = currentSignature
                                        onSubmit(selectedCategory, cleanMessage, clientSubmissionId)
                                    }
                                },
                                enabled = !isSubmitting,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = PrimaryGold,
                                    contentColor = PrimaryBackground
                                ),
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .weight(1.4f)
                                    .heightIn(min = 48.dp)
                                    .testTag("feedback_submit_button")
                            ) {
                                if (isSubmitting) {
                                    CircularProgressIndicator(
                                        color = PrimaryBackground,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier
                                            .size(18.dp)
                                            .testTag("feedback_loading_indicator")
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text("Sending...", fontWeight = FontWeight.Bold)
                                } else {
                                    Text("Submit Feedback", fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChildSafetyStandardsDialog(
    onDismiss: () -> Unit,
    onOpenSafetyFeedback: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = SecondaryBackground,
        icon = {
            Icon(
                imageVector = Icons.Outlined.Shield,
                contentDescription = null,
                tint = SecondaryGold
            )
        },
        title = { SparkMeetDialogTitle(title = "Child Safety & Community Standards") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "SparkMeet is strictly for adults aged 18 and older and maintains a zero-tolerance policy against Child Sexual Abuse and Exploitation (CSAE) or any minor-related harm.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = PrimaryText
                )
                Text(
                    text = "• Report or block any member anytime from their profile or chat menu.\n• Submit safety concerns directly inside the app using our Child Safety feedback category.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onOpenSafetyFeedback,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrimaryGold,
                    contentColor = PrimaryBackground
                ),
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("safety_standards_report_button")
            ) {
                Text("Report Safety Concern", fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("safety_standards_close_button")
            ) {
                Text("Close", color = SecondaryGold)
            }
        }
    )
}
