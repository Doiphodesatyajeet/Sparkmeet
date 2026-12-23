package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.BuildConfig
import com.example.data.model.FeedbackCategory
import com.example.data.model.InAppFeedbackSubmissionState
import com.example.data.model.UserProfile
import com.example.data.preferences.ThemeMode
import com.example.ui.components.ChildSafetyStandardsDialog
import com.example.ui.components.InAppFeedbackDialog
import com.example.ui.components.ProfileAvatar
import com.example.ui.components.SparkMeetDialogTitle
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.components.SparkMeetWordmark
import com.example.ui.theme.BorderColor
import com.example.ui.theme.CardBackground
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryBackground
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    soundEnabled: Boolean,
    blockedProfiles: List<UserProfile>,
    onBack: () -> Unit,
    onSelectThemeMode: (ThemeMode) -> Unit,
    onToggleSound: (Boolean) -> Unit,
    onUnblockUser: (String) -> Unit,
    onSignOut: () -> Unit,
    onDeleteAccount: ((Boolean, String?) -> Unit) -> Unit,
    onShowMessage: (String) -> Unit,
    onNotificationPermissionResult: (Boolean) -> Unit = {},
    feedbackSubmissionState: InAppFeedbackSubmissionState = InAppFeedbackSubmissionState.Idle,
    onSubmitFeedback: (FeedbackCategory, String, String) -> Unit = { _, _, _ -> },
    onResetFeedbackState: () -> Unit = {}
) {
    val context = LocalContext.current
    var showBlockedDialog by remember { mutableStateOf(false) }
    var showSignOutDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showFeedbackDialog by remember { mutableStateOf(false) }
    var showSafetyStandardsDialog by remember { mutableStateOf(false) }
    var initialFeedbackCategory by remember { mutableStateOf(FeedbackCategory.GENERAL_FEEDBACK) }
    var isDeleting by remember { mutableStateOf(false) }

    var notificationsGranted by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else true
        )
    }

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        notificationsGranted = granted
        onNotificationPermissionResult(granted)
        onShowMessage(if (granted) "Notifications enabled!" else "You can enable notifications anytime in system settings.")
    }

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
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SparkMeetLogoBadge(size = 28.dp, contentDescription = null)
                            Spacer(modifier = Modifier.width(10.dp))
                            Text("Settings")
                        }
                    },
                    navigationIcon = {
                        IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    }
                )
                HorizontalDivider(color = BorderColor, thickness = 1.dp)
            }
        },
        modifier = Modifier.testTag("settings_screen")
    ) { innerPadding ->
        Column(
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .background(PrimaryBackground)
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
        ) {
            // Appearance card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = CardBackground),
                border = BorderStroke(1.dp, BorderColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Appearance",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryGold
                    )
                    Spacer(modifier = Modifier.height(10.dp))
                    ThemeMode.entries.forEach { mode ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelectThemeMode(mode) }
                                .padding(vertical = 6.dp)
                                .testTag("theme_option_${mode.name}")
                        ) {
                            RadioButton(
                                selected = themeMode == mode,
                                onClick = { onSelectThemeMode(mode) },
                                colors = RadioButtonDefaults.colors(
                                    selectedColor = SecondaryGold,
                                    unselectedColor = SecondaryText
                                )
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(mode.label, style = MaterialTheme.typography.bodyLarge, color = PrimaryText)
                        }
                    }
                }
            }

            // Preferences & Privacy card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = CardBackground),
                border = BorderStroke(1.dp, BorderColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Preferences & Privacy",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryGold
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 6.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Sound Effects", style = MaterialTheme.typography.bodyLarge, color = PrimaryText)
                            Text(
                                "Subtle chimes for matches, messages & likes",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText
                            )
                        }
                        Switch(
                            checked = soundEnabled,
                            onCheckedChange = onToggleSound,
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = PrimaryBackground,
                                checkedTrackColor = PrimaryGold
                            )
                        )
                    }

                    HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 6.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !notificationsGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                            }
                            .padding(vertical = 10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Push Notifications", style = MaterialTheme.typography.bodyLarge, color = PrimaryText)
                            Text(
                                if (notificationsGranted) "Allowed on this device" else "Tap to allow message & match alerts",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText
                            )
                        }
                        Icon(
                            imageVector = Icons.Outlined.Notifications,
                            contentDescription = null,
                            tint = if (notificationsGranted) SecondaryGold else SecondaryText
                        )
                    }

                    HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 6.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showBlockedDialog = true }
                            .padding(vertical = 10.dp)
                            .testTag("settings_blocked_users")
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Blocked Members", style = MaterialTheme.typography.bodyLarge, color = PrimaryText)
                            Text(
                                "${blockedProfiles.size} blocked",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText
                            )
                        }
                        Icon(Icons.Outlined.Block, contentDescription = null, tint = SecondaryGold)
                    }
                }
            }

            // Help & Safety card (In-App Feedback Mechanism & Child Safety Standards)
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = CardBackground),
                border = BorderStroke(1.dp, BorderColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
                    .testTag("settings_help_safety_card")
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Help & Safety",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryGold
                    )
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable {
                                onResetFeedbackState()
                                initialFeedbackCategory = FeedbackCategory.GENERAL_FEEDBACK
                                showFeedbackDialog = true
                            }
                            .padding(vertical = 8.dp)
                            .testTag("settings_send_feedback")
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Send Feedback", style = MaterialTheme.typography.bodyLarge, color = PrimaryText)
                            Text(
                                "Share feedback, report a safety concern, or suggest improvements",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Outlined.Feedback,
                            contentDescription = "Send Feedback",
                            tint = SecondaryGold
                        )
                    }

                    HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 6.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable { showSafetyStandardsDialog = true }
                            .padding(vertical = 8.dp)
                            .testTag("settings_safety_standards")
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                "Child Safety & Community Standards",
                                style = MaterialTheme.typography.bodyLarge,
                                color = PrimaryText
                            )
                            Text(
                                "18+ safety policy, reporting & blocking guidance",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        Icon(
                            imageVector = Icons.Outlined.Shield,
                            contentDescription = "Child Safety & Community Standards",
                            tint = SecondaryGold
                        )
                    }
                }
            }

            // Account card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = CardBackground),
                border = BorderStroke(1.dp, BorderColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Account",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SecondaryGold
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showSignOutDialog = true }
                            .padding(vertical = 12.dp)
                            .testTag("settings_sign_out")
                    ) {
                        Icon(Icons.AutoMirrored.Outlined.Logout, contentDescription = null, tint = SecondaryGold)
                        Spacer(modifier = Modifier.width(12.dp))
                        Text("Sign Out", style = MaterialTheme.typography.bodyLarge, color = PrimaryText)
                    }

                    HorizontalDivider(color = BorderColor, modifier = Modifier.padding(vertical = 4.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showDeleteDialog = true }
                            .padding(vertical = 12.dp)
                            .testTag("settings_delete_account")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteForever,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Text(
                            text = "Delete Account",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            }

            // Branded About Card
            Card(
                shape = RoundedCornerShape(20.dp),
                colors = CardDefaults.cardColors(containerColor = CardBackground),
                border = BorderStroke(1.dp, PrimaryGold.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 600.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    SparkMeetWordmark(
                        badgeSize = 38.dp,
                        fontSize = 19.sp,
                        subtitle = "Version ${BuildConfig.VERSION_NAME} • SparkMeet Dating"
                    )
                }
            }
        }
    }

    if (showBlockedDialog) {
        AlertDialog(
            onDismissRequest = { showBlockedDialog = false },
            containerColor = SecondaryBackground,
            title = { SparkMeetDialogTitle(title = "Blocked Members") },
            text = {
                if (blockedProfiles.isEmpty()) {
                    Text("You haven't blocked anyone.", color = SecondaryText)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        blockedProfiles.forEach { user ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ProfileAvatar(
                                    photoUrl = user.primaryPhotoUrl,
                                    contentDescription = user.displayName,
                                    size = 36.dp,
                                    gender = user.gender
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(user.displayName, color = PrimaryText, modifier = Modifier.weight(1f))
                                TextButton(onClick = { onUnblockUser(user.userId) }) {
                                    Text("Unblock", color = SecondaryGold)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBlockedDialog = false }) { Text("Close") }
            }
        )
    }

    if (showSignOutDialog) {
        AlertDialog(
            onDismissRequest = { showSignOutDialog = false },
            containerColor = SecondaryBackground,
            title = { SparkMeetDialogTitle(title = "Sign Out?") },
            text = { Text("You can sign back in anytime with your Google account.", color = SecondaryText) },
            confirmButton = {
                Button(
                    onClick = {
                        showSignOutDialog = false
                        onSignOut()
                    }
                ) { Text("Sign Out", fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { showSignOutDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { if (!isDeleting) showDeleteDialog = false },
            containerColor = SecondaryBackground,
            title = { SparkMeetDialogTitle(title = "Delete Account Permanently?") },
            text = {
                Text(
                    "This deletes your profile, matches, likes, and messages permanently.",
                    color = SecondaryText
                )
            },
            confirmButton = {
                Button(
                    enabled = !isDeleting,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        isDeleting = true
                        onDeleteAccount { ok, err ->
                            isDeleting = false
                            showDeleteDialog = false
                            if (!ok) {
                                onShowMessage(err ?: "Could not delete account.")
                            }
                        }
                    }
                ) {
                    if (isDeleting) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.onError,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp)
                        )
                    } else {
                        Text("Delete")
                    }
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = { showDeleteDialog = false }
                ) { Text("Cancel") }
            }
        )
    }

    if (showSafetyStandardsDialog) {
        ChildSafetyStandardsDialog(
            onDismiss = { showSafetyStandardsDialog = false },
            onOpenSafetyFeedback = {
                showSafetyStandardsDialog = false
                onResetFeedbackState()
                initialFeedbackCategory = FeedbackCategory.CHILD_SAFETY
                showFeedbackDialog = true
            }
        )
    }

    if (showFeedbackDialog) {
        InAppFeedbackDialog(
            submissionState = feedbackSubmissionState,
            initialCategory = initialFeedbackCategory,
            onSubmit = onSubmitFeedback,
            onDismiss = {
                showFeedbackDialog = false
                onResetFeedbackState()
            },
            onClearState = onResetFeedbackState
        )
    }
}
