package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.EDUCATION_OPTIONS
import com.example.data.model.GENDER_OPTIONS
import com.example.data.model.PROFESSION_OPTIONS
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.ui.components.InterestChip
import com.example.ui.components.SparkPrimaryButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EditProfileScreen(
    currentUser: UserProfile,
    isSaving: Boolean,
    onBack: () -> Unit,
    onSave: (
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
    var selectedInterests by remember(currentUser.userId) { mutableStateOf(currentUser.allInterests.toSet()) }
    var pickedPhotoUri by remember { mutableStateOf<Uri?>(null) }
    var showDatePicker by remember { mutableStateOf(false) }

    LaunchedEffect(currentUser.userId, currentUser.effectiveBirthDate) {
        if (!birthDateEditedByUser && birthDate.isBlank() && currentUser.effectiveBirthDate.isNotBlank()) {
            birthDate = currentUser.effectiveBirthDate
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) pickedPhotoUri = uri
    }

    val availableInterests = remember(currentUser.userId, currentUser.allInterests) {
        (SOCIAL_INTEREST_OPTIONS + currentUser.allInterests).distinct()
    }

    if (showDatePicker) {
        val maxUtcMillis = remember { System.currentTimeMillis() }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = parseEditBirthDateMillis(birthDate),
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
                            birthDate = formatEditBirthDateMillis(millis)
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Edit Profile")
                        Text(
                            text = stringResource(R.string.edit_profile_app_brand),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("edit_profile_app_brand")
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        modifier = Modifier.testTag("edit_profile_screen")
    ) { innerPadding ->
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
                .widthIn(max = 600.dp)
        ) {
            Box(
                contentAlignment = Alignment.BottomEnd,
                modifier = Modifier
                    .size(104.dp)
                    .clickable {
                        photoPicker.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                    .testTag("edit_profile_photo_picker")
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primaryContainer)
                        .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
                ) {
                    val preview: Any? = pickedPhotoUri ?: currentUser.primaryPhotoUrl.takeIf { it.isNotBlank() }
                    if (preview != null) {
                        AsyncImage(
                            model = preview,
                            contentDescription = "Profile photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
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
                        contentDescription = "Change photo",
                        tint = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.testTag("edit_profile_community_label")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Groups,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = stringResource(R.string.matang_samaj_community_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Full Name *") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edit_profile_name_input")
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
                    .testTag("edit_profile_username_input")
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
                                modifier = Modifier.testTag("edit_profile_dob_clear_button")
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
                    .testTag("edit_profile_dob_input")
            )
            Spacer(modifier = Modifier.height(12.dp))

            EditProfileDropdownField(
                value = gender,
                label = "Gender",
                options = GENDER_OPTIONS,
                onSelected = { gender = it },
                fieldTestTag = "edit_profile_gender_input",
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
                        .testTag("edit_profile_city_input")
                )
                OutlinedTextField(
                    value = country,
                    onValueChange = { country = it },
                    label = { Text("Country") },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("edit_profile_country_input")
                )
            }
            Spacer(modifier = Modifier.height(12.dp))

            OutlinedTextField(
                value = bio,
                onValueChange = { if (it.length <= 300) bio = it },
                label = { Text("Bio") },
                minLines = 3,
                maxLines = 4,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("edit_profile_bio_input")
            )
            Spacer(modifier = Modifier.height(12.dp))

            EditProfileDropdownField(
                value = occupation,
                label = "Profession / Occupation",
                options = PROFESSION_OPTIONS,
                onSelected = { occupation = it },
                fieldTestTag = "edit_profile_occupation_input",
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(12.dp))

            EditProfileDropdownField(
                value = education,
                label = "Education",
                options = EDUCATION_OPTIONS,
                onSelected = { education = it },
                fieldTestTag = "edit_profile_education_input",
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(18.dp))

            Text(
                text = "Interests",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                availableInterests.forEach { interest ->
                    val isSelected = interest in selectedInterests
                    InterestChip(
                        label = interest,
                        selected = isSelected,
                        onClick = {
                            selectedInterests = if (isSelected) selectedInterests - interest else selectedInterests + interest
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(26.dp))

            SparkPrimaryButton(
                text = "Save Changes",
                isLoading = isSaving,
                onClick = {
                    val cleanUsername = username.trim().removePrefix("@")
                    when {
                        name.trim().length < 2 -> onShowMessage("Please enter your name.")
                        cleanUsername.isBlank() -> onShowMessage("Please choose a username.")
                        else -> onSave(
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
                    .testTag("save_profile_changes_button")
            )
            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditProfileDropdownField(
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

private fun parseEditBirthDateMillis(raw: String): Long? {
    if (raw.isBlank()) return null
    return runCatching {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
            isLenient = false
        }
        fmt.parse(raw.trim())?.time
    }.getOrNull()
}

private fun formatEditBirthDateMillis(millis: Long): String {
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    return fmt.format(Date(millis))
}
