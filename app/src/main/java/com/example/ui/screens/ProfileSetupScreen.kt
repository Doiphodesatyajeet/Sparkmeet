package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.data.model.EDUCATION_OPTIONS
import com.example.data.model.GENDER_OPTIONS
import com.example.data.model.PROFESSION_OPTIONS
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.ui.components.InterestChip
import com.example.ui.components.SparkMeetWordmark
import com.example.ui.components.SparkPrimaryButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProfileSetupScreen(
    currentUser: UserProfile,
    isSaving: Boolean,
    onSaveProfile: (
        name: String,
        username: String,
        city: String,
        country: String,
        bio: String,
        interests: List<String>,
        occupation: String,
        education: String,
        newPhotoUri: Uri?,
        gender: String,
        birthDate: String
    ) -> Unit,
    onShowMessage: (String) -> Unit
) {
    var name by remember(currentUser.userId) { mutableStateOf(currentUser.name.ifBlank { currentUser.firstName }) }
    var username by remember(currentUser.userId) { mutableStateOf(currentUser.username) }
    var birthDate by remember(currentUser.userId) { mutableStateOf(currentUser.effectiveBirthDate) }
    var birthDateEditedByUser by remember(currentUser.userId) { mutableStateOf(false) }
    var gender by remember(currentUser.userId) { mutableStateOf(currentUser.gender) }
    var city by remember(currentUser.userId) { mutableStateOf(currentUser.city) }
    var country by remember(currentUser.userId) { mutableStateOf(currentUser.country) }
    var bio by remember(currentUser.userId) { mutableStateOf(currentUser.effectiveBio) }
    var occupation by remember(currentUser.userId) { mutableStateOf(currentUser.occupation) }
    var education by remember(currentUser.userId) { mutableStateOf(currentUser.education) }
    var selectedInterests by remember(currentUser.userId) {
        mutableStateOf(currentUser.allInterests.toSet())
    }
    var pickedPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }

    LaunchedEffect(currentUser.userId, currentUser.effectiveBirthDate) {
        if (!birthDateEditedByUser && birthDate.isBlank() && currentUser.effectiveBirthDate.isNotBlank()) {
            birthDate = currentUser.effectiveBirthDate
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) pickedPhotoUri = uri
    }

    if (showDatePicker) {
        val maxUtcMillis = remember { System.currentTimeMillis() }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = parseSetupBirthDateMillis(birthDate),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long): Boolean = utcTimeMillis <= maxUtcMillis
            }
        )
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            birthDate = formatSetupBirthDateMillis(millis)
                            birthDateEditedByUser = true
                        }
                        showDatePicker = false
                    }
                ) {
                    Text("OK")
                }
            },
            dismissButton = {
                Row {
                    if (birthDate.isNotBlank()) {
                        TextButton(
                            onClick = {
                                birthDate = ""
                                birthDateEditedByUser = true
                                showDatePicker = false
                            }
                        ) {
                            Text("Clear")
                        }
                    }
                    TextButton(onClick = { showDatePicker = false }) {
                        Text("Cancel")
                    }
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("profile_setup_screen")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
                .widthIn(max = 600.dp)
        ) {
            SparkMeetWordmark(
                badgeSize = 32.dp,
                fontSize = 20.sp,
                modifier = Modifier.align(Alignment.Start)
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = "Set Up Your Profile",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Tell the Matang Connect community a little about yourself so friends can find you.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(22.dp))

            Box(
                contentAlignment = Alignment.BottomEnd,
                modifier = Modifier
                    .size(104.dp)
                    .clickable {
                        photoPickerLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                    .testTag("setup_photo_picker")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                ) {
                    val previewModel: Any? = pickedPhotoUri ?: currentUser.primaryPhotoUrl.takeIf { it.isNotBlank() }
                    if (previewModel != null) {
                        AsyncImage(
                            model = previewModel,
                            contentDescription = "Profile photo preview",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = "Choose photo",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(48.dp)
                        )
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary)
                ) {
                    Icon(
                        imageVector = Icons.Default.AddAPhoto,
                        contentDescription = "Pick photo",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Full Name *") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_name_input")
            )
            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = username,
                onValueChange = { username = it.lowercase().filter { ch -> ch.isLetterOrDigit() || ch == '_' || ch == '.' } },
                label = { Text("Username *") },
                prefix = { Text("@") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_username_input")
            )
            Spacer(modifier = Modifier.height(12.dp))

            val dobInteractionSource = remember { MutableInteractionSource() }
            LaunchedEffect(dobInteractionSource) {
                dobInteractionSource.interactions.collect { interaction ->
                    if (interaction is PressInteraction.Release) {
                        showDatePicker = true
                    }
                }
            }
            OutlinedTextField(
                value = birthDate,
                onValueChange = {},
                readOnly = true,
                interactionSource = dobInteractionSource,
                label = { Text("Date of Birth") },
                placeholder = { Text("YYYY-MM-DD (Optional)") },
                singleLine = true,
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (birthDate.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    birthDate = ""
                                    birthDateEditedByUser = true
                                },
                                modifier = Modifier.testTag("setup_dob_clear_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Clear Date of Birth"
                                )
                            }
                        }
                        IconButton(onClick = { showDatePicker = true }) {
                            Icon(
                                imageVector = Icons.Default.CalendarToday,
                                contentDescription = "Select Date of Birth"
                            )
                        }
                    }
                },
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_dob_input")
            )
            Spacer(modifier = Modifier.height(12.dp))

            SetupDropdownField(
                value = gender,
                label = "Gender",
                options = GENDER_OPTIONS,
                onSelected = { gender = it },
                fieldTestTag = "setup_gender_input",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = city,
                    onValueChange = { city = it },
                    label = { Text("City") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("setup_city_input")
                )
                OutlinedTextField(
                    value = country,
                    onValueChange = { country = it },
                    label = { Text("Country") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("setup_country_input")
                )
            }
            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = bio,
                onValueChange = { if (it.length <= 300) bio = it },
                label = { Text("About You") },
                placeholder = { Text("What are you into? Looking to meet friends for coffee, tech, music...") },
                minLines = 3,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_bio_input")
            )
            Spacer(modifier = Modifier.height(12.dp))

            SetupDropdownField(
                value = occupation,
                label = "Profession / Occupation",
                options = PROFESSION_OPTIONS,
                onSelected = { occupation = it },
                fieldTestTag = "setup_occupation_input",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))

            SetupDropdownField(
                value = education,
                label = "Education",
                options = EDUCATION_OPTIONS,
                onSelected = { education = it },
                fieldTestTag = "setup_education_input",
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "Pick Your Interests (${selectedInterests.size} selected)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SOCIAL_INTEREST_OPTIONS.forEach { interest ->
                    val isSelected = interest in selectedInterests
                    InterestChip(
                        label = interest,
                        selected = isSelected,
                        onClick = {
                            selectedInterests = if (isSelected) {
                                selectedInterests - interest
                            } else {
                                selectedInterests + interest
                            }
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            SparkPrimaryButton(
                text = "Complete Profile",
                isLoading = isSaving,
                onClick = {
                    val cleanUsername = username.trim().removePrefix("@")
                    when {
                        name.trim().length < 2 -> onShowMessage("Please enter your name.")
                        cleanUsername.isBlank() -> onShowMessage("Please choose a username.")
                        else -> onSaveProfile(
                            name,
                            cleanUsername,
                            city,
                            country,
                            bio,
                            selectedInterests.toList(),
                            occupation,
                            education,
                            pickedPhotoUri,
                            gender,
                            birthDate
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_complete_button")
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupDropdownField(
    value: String,
    label: String,
    options: List<String>,
    onSelected: (String) -> Unit,
    fieldTestTag: String,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(
        expanded = expanded,
        onExpandedChange = { expanded = !expanded },
        modifier = modifier
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            placeholder = { Text("Optional") },
            singleLine = true,
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (value.isNotBlank()) {
                        IconButton(
                            onClick = {
                                onSelected("")
                                expanded = false
                            },
                            modifier = Modifier.testTag("${fieldTestTag}_clear")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Clear $label"
                            )
                        }
                    }
                    ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded)
                }
            },
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable, enabled = true)
                .fillMaxWidth()
                .testTag(fieldTestTag)
        )
        ExposedDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(option) },
                    onClick = {
                        onSelected(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

private fun parseSetupBirthDateMillis(raw: String): Long? {
    if (raw.isBlank()) return null
    return runCatching {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        fmt.parse(raw.trim())?.time
    }.getOrNull()
}

private fun formatSetupBirthDateMillis(millis: Long): String {
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return fmt.format(Date(millis))
}
