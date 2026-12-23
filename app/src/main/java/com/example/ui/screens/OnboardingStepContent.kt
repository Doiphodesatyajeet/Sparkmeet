package com.example.ui.screens

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Female
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Male
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Transgender
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.model.DATING_PREFERENCE_OPTIONS
import com.example.data.model.GENDER_OPTIONS
import com.example.data.model.MIN_ONBOARDING_INTERESTS
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.data.model.calculateAgeFromBirthDate
import com.example.data.model.isAtLeast18YearsOld
import com.example.data.model.isPlaceholderSparkName
import com.example.data.model.resolveAvatarPlaceholder
import com.example.ui.components.DiscoverUserCard
import com.example.ui.components.InterestChip

@Composable
internal fun StepHeader(
    title: String,
    subtitle: String
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
internal fun Step1NameContent(
    name: String,
    onNameChange: (String) -> Unit,
    isNameValid: Boolean,
    onSubmitNext: () -> Unit
) {
    StepHeader(
        title = "What's your name?",
        subtitle = "This is how you'll appear on your SparkMeet profile."
    )
    Spacer(modifier = Modifier.height(28.dp))

    OutlinedTextField(
        value = name,
        onValueChange = { if (it.length <= 50) onNameChange(it) },
        label = { Text("Your Name") },
        placeholder = { Text("e.g. Aarav") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done
        ),
        keyboardActions = KeyboardActions(
            onDone = { if (isNameValid) onSubmitNext() }
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setup_name_input")
    )

    Spacer(modifier = Modifier.height(10.dp))
    val trimmed = name.trim()
    val helperText = when {
        trimmed.isEmpty() -> "Enter at least 2 characters to continue."
        trimmed.length < 2 -> "Name must be at least 2 characters."
        isPlaceholderSparkName(trimmed) -> "Please enter your real name."
        else -> "Looks great! You can update this anytime in Profile."
    }
    Text(
        text = helperText,
        style = MaterialTheme.typography.bodySmall,
        color = if (!isNameValid && trimmed.isNotEmpty()) {
            MaterialTheme.colorScheme.error
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
internal fun Step2BirthDateContent(
    birthDate: String,
    onOpenDatePicker: () -> Unit
) {
    StepHeader(
        title = "When's your birthday?",
        subtitle = "You must be at least 18 years old to join SparkMeet. Only your age is shown on your profile."
    )
    Spacer(modifier = Modifier.height(28.dp))

    val dobInteractionSource = remember { MutableInteractionSource() }
    LaunchedEffect(dobInteractionSource) {
        dobInteractionSource.interactions.collect { interaction ->
            if (interaction is PressInteraction.Release) {
                onOpenDatePicker()
            }
        }
    }

    OutlinedTextField(
        value = birthDate,
        onValueChange = {},
        readOnly = true,
        interactionSource = dobInteractionSource,
        label = { Text("Date of Birth") },
        placeholder = { Text("YYYY-MM-DD") },
        singleLine = true,
        trailingIcon = {
            IconButton(onClick = onOpenDatePicker) {
                Icon(
                    imageVector = Icons.Default.CalendarToday,
                    contentDescription = "Select Date of Birth",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        },
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setup_dob_input")
    )

    Spacer(modifier = Modifier.height(14.dp))

    val age = calculateAgeFromBirthDate(birthDate)
    val isAdult = isAtLeast18YearsOld(birthDate)

    when {
        birthDate.isBlank() -> {
            OutlinedButton(
                onClick = onOpenDatePicker,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 50.dp)
                    .testTag("setup_dob_picker_button")
            ) {
                Icon(Icons.Default.CalendarToday, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Select Birthday", fontWeight = FontWeight.SemiBold)
            }
        }
        isAdult && age != null -> {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primaryContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_dob_age_badge")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Age verified: $age years old",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
        else -> {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.error.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("setup_dob_error")
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "You must be at least 18 years old to join SparkMeet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
internal fun Step3GenderContent(
    selectedGender: String,
    onSelectGender: (String) -> Unit
) {
    StepHeader(
        title = "How do you identify?",
        subtitle = "Select the option that best describes you."
    )
    Spacer(modifier = Modifier.height(24.dp))

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GENDER_OPTIONS.forEach { option ->
            val icon = when (option) {
                "Male" -> Icons.Default.Male
                "Female" -> Icons.Default.Female
                "Other" -> Icons.Default.Transgender
                else -> Icons.Default.Person
            }
            SelectionChoiceCard(
                title = option,
                subtitle = when (option) {
                    "Male" -> "Includes signature Male Golden Avatar option"
                    "Female" -> "Includes signature Female Golden Avatar option"
                    else -> "Includes signature Neutral Golden Avatar option"
                },
                icon = icon,
                selected = selectedGender == option,
                onClick = { onSelectGender(option) },
                testTag = "setup_gender_option_$option"
            )
        }
    }
}

@Composable
internal fun Step4DatingPreferenceContent(
    selectedPreference: String,
    onSelectPreference: (String) -> Unit
) {
    StepHeader(
        title = "Who would you like to meet?",
        subtitle = "Your Discover feed will match this preference. You can change it anytime."
    )
    Spacer(modifier = Modifier.height(24.dp))

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DATING_PREFERENCE_OPTIONS.forEach { option ->
            val icon = when (option) {
                "Men" -> Icons.Default.Male
                "Women" -> Icons.Default.Female
                else -> Icons.Default.Groups
            }
            val desc = when (option) {
                "Men" -> "Show me men on Discover"
                "Women" -> "Show me women on Discover"
                else -> "Show me everyone on Discover"
            }
            SelectionChoiceCard(
                title = option,
                subtitle = desc,
                icon = icon,
                selected = selectedPreference == option,
                onClick = { onSelectPreference(option) },
                testTag = "setup_pref_option_$option"
            )
        }
    }
}

@Composable
internal fun Step5LocationContent(
    city: String,
    country: String,
    isResolvingLocation: Boolean,
    onCityChange: (String) -> Unit,
    onCountryChange: (String) -> Unit,
    onUseCurrentLocationClick: () -> Unit
) {
    StepHeader(
        title = "Where are you located?",
        subtitle = "Enter your city and country manually, or optionally fill them using your current location."
    )
    Spacer(modifier = Modifier.height(24.dp))

    OutlinedTextField(
        value = city,
        onValueChange = onCityChange,
        label = { Text("City *") },
        placeholder = { Text("e.g. Pune") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Next
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setup_city_input")
    )
    Spacer(modifier = Modifier.height(14.dp))

    OutlinedTextField(
        value = country,
        onValueChange = onCountryChange,
        label = { Text("Country *") },
        placeholder = { Text("e.g. India") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Words,
            imeAction = ImeAction.Done
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setup_country_input")
    )

    Spacer(modifier = Modifier.height(18.dp))

    OutlinedButton(
        onClick = onUseCurrentLocationClick,
        enabled = !isResolvingLocation,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .testTag("setup_use_location_button")
    ) {
        if (isResolvingLocation) {
            CircularProgressIndicator(
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text("Detecting location...")
        } else {
            Icon(
                imageVector = Icons.Default.MyLocation,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text("Use Current Location", fontWeight = FontWeight.Medium)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Step6InterestsContent(
    selectedInterests: Set<String>,
    onToggleInterest: (String) -> Unit
) {
    StepHeader(
        title = "What are you into?",
        subtitle = "Pick at least $MIN_ONBOARDING_INTERESTS interests so we can highlight what you share with matches."
    )
    Spacer(modifier = Modifier.height(14.dp))

    val metMin = selectedInterests.size >= MIN_ONBOARDING_INTERESTS
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = if (metMin) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
        border = BorderStroke(
            1.dp,
            if (metMin) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        ),
        modifier = Modifier.testTag("setup_interests_count")
    ) {
        Text(
            text = "${selectedInterests.size} selected (minimum $MIN_ONBOARDING_INTERESTS)",
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (metMin) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
        )
    }

    Spacer(modifier = Modifier.height(18.dp))

    val options = remember(selectedInterests) {
        (SOCIAL_INTEREST_OPTIONS + selectedInterests).distinct()
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        options.forEach { interest ->
            InterestChip(
                label = interest,
                selected = interest in selectedInterests,
                onClick = { onToggleInterest(interest) }
            )
        }
    }
}

@Composable
internal fun Step7BioContent(
    bio: String,
    onBioChange: (String) -> Unit
) {
    StepHeader(
        title = "Tell people a bit about you",
        subtitle = "Write a short, warm intro—or skip this step and add one later."
    )
    Spacer(modifier = Modifier.height(24.dp))

    OutlinedTextField(
        value = bio,
        onValueChange = { if (it.length <= 300) onBioChange(it) },
        label = { Text("About You (Optional)") },
        placeholder = { Text("Coffee lover, weekend hiker, looking for genuine conversation...") },
        minLines = 4,
        maxLines = 6,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setup_bio_input")
    )

    Spacer(modifier = Modifier.height(8.dp))
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "Optional • Can be skipped",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = "${bio.length}/300",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.primary
        )
    }
}

@Composable
internal fun Step8PhotoContent(
    gender: String,
    existingPhotoUrl: String,
    pickedPhotoUri: Uri?,
    clearPhoto: Boolean,
    onChooseFromGallery: () -> Unit,
    onTakePhoto: () -> Unit,
    onUseGoldenAvatar: () -> Unit
) {
    StepHeader(
        title = "Your profile look",
        subtitle = "Upload a personal photo, or continue seamlessly with your signature SparkMeet Golden Avatar."
    )
    Spacer(modifier = Modifier.height(26.dp))

    val activePersonalModel: Any? = when {
        pickedPhotoUri != null -> pickedPhotoUri
        !clearPhoto && existingPhotoUrl.isNotBlank() -> existingPhotoUrl
        else -> null
    }
    val fallbackAvatarRes = resolveAvatarPlaceholder(gender)
    val avatarLabel = when {
        activePersonalModel != null -> "Personal Photo Selected"
        gender.equals("Male", ignoreCase = true) -> "Male Golden Avatar Active"
        gender.equals("Female", ignoreCase = true) -> "Female Golden Avatar Active"
        else -> "Signature Golden Avatar Active"
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            contentAlignment = Alignment.BottomEnd,
            modifier = Modifier
                .size(164.dp)
                .clickable(onClick = onChooseFromGallery)
                .testTag("setup_photo_preview")
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(2.5.dp, MaterialTheme.colorScheme.primary, CircleShape)
            ) {
                if (activePersonalModel != null) {
                    AsyncImage(
                        model = activePersonalModel,
                        contentDescription = "Selected profile photo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Image(
                        painter = painterResource(id = fallbackAvatarRes),
                        contentDescription = avatarLabel,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
                    .border(2.dp, MaterialTheme.colorScheme.background, CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.AddAPhoto,
                    contentDescription = "Choose photo",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Surface(
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f))
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = avatarLabel,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.secondary,
                    modifier = Modifier.testTag("setup_avatar_status_label")
                )
            }
        }

        Spacer(modifier = Modifier.height(22.dp))

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedButton(
                onClick = onChooseFromGallery,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp)
                    .testTag("setup_photo_picker")
            ) {
                Icon(Icons.Default.PhotoLibrary, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Gallery", fontWeight = FontWeight.SemiBold)
            }

            OutlinedButton(
                onClick = onTakePhoto,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 50.dp)
                    .testTag("setup_take_photo_button")
            ) {
                Icon(Icons.Default.CameraAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Take Photo", fontWeight = FontWeight.SemiBold)
            }
        }

        if (activePersonalModel != null) {
            Spacer(modifier = Modifier.height(10.dp))
            TextButton(
                onClick = onUseGoldenAvatar,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("setup_use_golden_avatar_button")
            ) {
                Icon(
                    imageVector = Icons.Default.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Use Golden Avatar Instead")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun Step9PreviewContent(
    previewUser: UserProfile,
    previewPhotoUri: Uri?,
    onEditDetails: () -> Unit
) {
    StepHeader(
        title = "Preview your dating card",
        subtitle = "This is how other members will see your profile on Discover."
    )
    Spacer(modifier = Modifier.height(18.dp))

    DiscoverUserCard(
        user = previewUser,
        isConnected = false,
        isRequestSent = false,
        hasIncomingRequest = false,
        onCardClick = {},
        onPrimaryAction = {},
        overridePhotoUri = previewPhotoUri,
        modifier = Modifier.testTag("setup_preview_card")
    )

    Spacer(modifier = Modifier.height(16.dp))

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("setup_preview_details_card")
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Profile Summary",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                TextButton(
                    onClick = onEditDetails,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("setup_edit_details_button")
                ) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Edit Details", fontWeight = FontWeight.SemiBold)
                }
            }

            PreviewDetailRow("Name & Age", previewUser.effectiveAge?.let { "${previewUser.displayName}, $it" } ?: previewUser.displayName)
            PreviewDetailRow("Gender", previewUser.gender.ifBlank { "Not specified" })
            PreviewDetailRow("Looking to Meet", previewUser.interestedIn.ifBlank { "Everyone" })
            PreviewDetailRow("Location", previewUser.displayLocation.ifBlank { "Not set" })
            PreviewDetailRow("About", previewUser.effectiveBio.ifBlank { "Skipped (you can add anytime)" })

            if (previewUser.allInterests.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    previewUser.allInterests.forEach { InterestChip(label = it) }
                }
            }
        }
    }
}

@Composable
private fun PreviewDetailRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
internal fun SelectionChoiceCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outline
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 68.dp)
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp)
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(
                        if (selected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.background
                    )
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
            Spacer(modifier = Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}
