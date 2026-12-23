package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.DATING_PREFERENCE_OPTIONS
import com.example.data.model.EDUCATION_OPTIONS
import com.example.data.model.GENDER_OPTIONS
import com.example.data.model.PROFESSION_OPTIONS
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.data.model.isAtLeast18YearsOld
import com.example.data.model.resolveAvatarPlaceholder
import com.example.ui.components.InterestChip
import com.example.ui.components.SparkMeetDialogTitle
import com.example.ui.components.SparkPrimaryButton
import com.example.util.LocationAndCameraHelper
import kotlinx.coroutines.launch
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
        birthDate: String,
        interestedIn: String,
        clearPhoto: Boolean
    ) -> Unit,
    onShowMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var name by remember(currentUser.userId) { mutableStateOf(currentUser.name.ifBlank { currentUser.firstName }) }
    var username by remember(currentUser.userId) { mutableStateOf(currentUser.username) }
    var birthDate by remember(currentUser.userId) { mutableStateOf(currentUser.effectiveBirthDate) }
    var birthDateEditedByUser by remember(currentUser.userId) { mutableStateOf(false) }
    var gender by remember(currentUser.userId) { mutableStateOf(currentUser.gender) }
    var interestedIn by remember(currentUser.userId) { mutableStateOf(currentUser.interestedIn) }
    var city by remember(currentUser.userId) { mutableStateOf(currentUser.city) }
    var country by remember(currentUser.userId) { mutableStateOf(currentUser.country) }
    var bio by remember(currentUser.userId) { mutableStateOf(currentUser.effectiveBio) }
    var occupation by remember(currentUser.userId) { mutableStateOf(currentUser.occupation) }
    var education by remember(currentUser.userId) { mutableStateOf(currentUser.education) }
    var selectedInterests by remember(currentUser.userId) { mutableStateOf(currentUser.allInterests.toSet()) }
    var pickedPhotoUri by remember(currentUser.userId) { mutableStateOf<Uri?>(null) }
    var clearPhoto by remember(currentUser.userId) { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showLocationRationale by remember { mutableStateOf(false) }
    var isResolvingLocation by remember { mutableStateOf(false) }

    LaunchedEffect(currentUser.userId, currentUser.effectiveBirthDate) {
        if (!birthDateEditedByUser && birthDate.isBlank() && currentUser.effectiveBirthDate.isNotBlank()) {
            birthDate = currentUser.effectiveBirthDate
        }
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pickedPhotoUri = uri
            clearPhoto = false
        }
    }

    fun fetchCoarseLocation() {
        scope.launch {
            isResolvingLocation = true
            val resolved = LocationAndCameraHelper.resolveLastKnownCityCountry(context)
            isResolvingLocation = false
            if (resolved != null) {
                if (resolved.city.isNotBlank()) city = resolved.city
                if (resolved.country.isNotBlank()) country = resolved.country
            } else {
                onShowMessage("Could not detect your city automatically. Please enter it manually.")
            }
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            fetchCoarseLocation()
        } else {
            onShowMessage("Location permission declined. You can enter your city and country manually.")
        }
    }

    val availableInterests = remember(currentUser.userId, currentUser.allInterests) {
        (SOCIAL_INTEREST_OPTIONS + currentUser.allInterests).distinct()
    }

    if (showLocationRationale) {
        AlertDialog(
            onDismissRequest = { showLocationRationale = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.primary,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { SparkMeetDialogTitle("Use Approximate Location?") },
            text = {
                Text("SparkMeet uses your approximate location once to fill in your City and Country. You can also type them manually.")
            },
            confirmButton = {
                Button(
                    onClick = {
                        showLocationRationale = false
                        locationPermissionLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    )
                ) { Text("Continue", fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showLocationRationale = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary)
                ) { Text("Enter Manually") }
            }
        )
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
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground,
                    navigationIconContentColor = MaterialTheme.colorScheme.primary
                ),
                title = {
                    Column {
                        Text(
                            text = "Edit Profile",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = stringResource(R.string.edit_profile_app_brand),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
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
            val preview: Any? = when {
                pickedPhotoUri != null -> pickedPhotoUri
                !clearPhoto && currentUser.primaryPhotoUrl.isNotBlank() -> currentUser.primaryPhotoUrl
                else -> null
            }

            Box(
                contentAlignment = Alignment.BottomEnd,
                modifier = Modifier
                    .size(108.dp)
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
                    if (preview != null) {
                        AsyncImage(
                            model = preview,
                            contentDescription = "Profile photo",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                    } else {
                        Image(
                            painter = painterResource(id = resolveAvatarPlaceholder(gender)),
                            contentDescription = "Golden Avatar",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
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

            if (preview != null) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = {
                        pickedPhotoUri = null
                        clearPhoto = true
                    },
                    modifier = Modifier.testTag("edit_profile_use_golden_avatar_button")
                ) {
                    Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Use Golden Avatar Instead")
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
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
                        text = stringResource(R.string.sparkmeet_community_label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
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

            EditProfileDropdownField(
                value = interestedIn,
                label = "Who would you like to meet?",
                options = DATING_PREFERENCE_OPTIONS,
                onSelected = { interestedIn = it },
                fieldTestTag = "edit_profile_interested_in_input",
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
            Spacer(modifier = Modifier.height(8.dp))
            TextButton(
                onClick = {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        fetchCoarseLocation()
                    } else {
                        showLocationRationale = true
                    }
                },
                enabled = !isResolvingLocation,
                modifier = Modifier
                    .align(Alignment.Start)
                    .testTag("edit_profile_use_location_button")
            ) {
                Icon(Icons.Default.MyLocation, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(if (isResolvingLocation) "Detecting location..." else "Use Current Location")
            }
            Spacer(modifier = Modifier.height(8.dp))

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
                        birthDate.isNotBlank() && !isAtLeast18YearsOld(birthDate) ->
                            onShowMessage("You must be at least 18 years old.")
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
                            birthDate,
                            interestedIn,
                            clearPhoto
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
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surface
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
