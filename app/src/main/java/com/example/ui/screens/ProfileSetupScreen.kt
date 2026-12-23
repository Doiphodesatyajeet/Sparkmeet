package com.example.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.example.data.model.DATING_PREFERENCE_OPTIONS
import com.example.data.model.GENDER_OPTIONS
import com.example.data.model.MIN_ONBOARDING_INTERESTS
import com.example.data.model.OnboardingStep
import com.example.data.model.UserProfile
import com.example.data.model.calculateAgeFromBirthDate
import com.example.data.model.determineInitialOnboardingStep
import com.example.data.model.isAtLeast18YearsOld
import com.example.data.model.isPlaceholderSparkName
import com.example.ui.components.SparkMeetDialogTitle
import com.example.ui.components.SparkMeetWordmark
import com.example.ui.components.SparkPrimaryButton
import com.example.util.LocationAndCameraHelper
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileSetupScreen(
    currentUser: UserProfile,
    isSaving: Boolean,
    onSaveStepProgress: (
        stepCompleted: Int,
        name: String,
        username: String,
        birthDate: String,
        gender: String,
        interestedIn: String,
        city: String,
        country: String,
        interests: List<String>,
        bio: String,
        newPhotoUri: Uri?,
        clearPhoto: Boolean,
        onResult: (Boolean) -> Unit
    ) -> Unit,
    onCompleteProfile: (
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

    var currentStep by remember(currentUser.userId) {
        mutableStateOf(determineInitialOnboardingStep(currentUser))
    }
    var hasUserNavigatedSteps by remember(currentUser.userId) { mutableStateOf(false) }

    var name by remember(currentUser.userId) {
        mutableStateOf(
            currentUser.name.ifBlank { currentUser.firstName }
                .takeIf { !isPlaceholderSparkName(it) }
                .orEmpty()
        )
    }
    var nameEdited by remember(currentUser.userId) { mutableStateOf(false) }

    val resolvedInitialUsername = remember(currentUser.userId, currentUser.username, currentUser.email) {
        currentUser.username.ifBlank {
            deriveDefaultUsername(
                name = currentUser.name.ifBlank { currentUser.firstName },
                email = currentUser.email,
                uid = currentUser.userId
            )
        }
    }
    var birthDate by remember(currentUser.userId) { mutableStateOf(currentUser.effectiveBirthDate) }
    var birthDateEditedByUser by remember(currentUser.userId) { mutableStateOf(false) }

    var gender by remember(currentUser.userId) { mutableStateOf(currentUser.gender) }
    var interestedIn by remember(currentUser.userId) { mutableStateOf(currentUser.interestedIn) }
    var city by remember(currentUser.userId) { mutableStateOf(currentUser.city) }
    var country by remember(currentUser.userId) { mutableStateOf(currentUser.country) }
    var bio by remember(currentUser.userId) { mutableStateOf(currentUser.effectiveBio) }
    var selectedInterests by remember(currentUser.userId) {
        mutableStateOf(currentUser.allInterests.toSet())
    }
    var pickedPhotoUri by remember(currentUser.userId) { mutableStateOf<Uri?>(null) }
    var clearPhoto by remember(currentUser.userId) { mutableStateOf(false) }

    var showDatePicker by remember { mutableStateOf(false) }
    var showLocationRationale by remember { mutableStateOf(false) }
    var showCameraRationale by remember { mutableStateOf(false) }
    var showEditStepSheet by remember { mutableStateOf(false) }
    var returnToPreviewAfterEdit by remember { mutableStateOf(false) }
    var isResolvingLocation by remember { mutableStateOf(false) }
    var pendingCameraUri by remember { mutableStateOf<Uri?>(null) }

    // Sync asynchronously fetched private birthDate or refreshed profile fields if user hasn't edited yet
    LaunchedEffect(
        currentUser.userId,
        currentUser.effectiveBirthDate,
        currentUser.onboardingStep
    ) {
        if (!birthDateEditedByUser && birthDate.isBlank() && currentUser.effectiveBirthDate.isNotBlank()) {
            birthDate = currentUser.effectiveBirthDate
        }
        if (!hasUserNavigatedSteps && !nameEdited && !birthDateEditedByUser) {
            currentStep = determineInitialOnboardingStep(currentUser)
        }
    }

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            pickedPhotoUri = uri
            clearPhoto = false
        }
    }

    val takePictureLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUri
        if (success && uri != null) {
            pickedPhotoUri = uri
            clearPhoto = false
        }
    }

    fun launchCameraCapture() {
        runCatching {
            val uri = LocationAndCameraHelper.createCameraCaptureUri(context)
            pendingCameraUri = uri
            takePictureLauncher.launch(uri)
        }.onFailure {
            onShowMessage("Camera is unavailable on this device. Please choose a photo from gallery.")
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraCapture()
        } else {
            onShowMessage("Camera permission declined. You can pick a photo from gallery or use your Golden Avatar.")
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

    val effectiveUsername = remember(resolvedInitialUsername, name) {
        resolvedInitialUsername.ifBlank {
            deriveDefaultUsername(name, currentUser.email, currentUser.userId)
        }
    }

    val isNameValid = remember(name) {
        val t = name.trim()
        t.length >= 2 && !isPlaceholderSparkName(t)
    }
    val isBirthDateValid = remember(birthDate) {
        isAtLeast18YearsOld(birthDate)
    }
    val isGenderValid = remember(gender) { gender in GENDER_OPTIONS }
    val isPreferenceValid = remember(interestedIn) { interestedIn in DATING_PREFERENCE_OPTIONS }
    val isLocationValid = remember(city, country) {
        city.trim().isNotBlank() && country.trim().isNotBlank()
    }
    val isInterestsValid = remember(selectedInterests) {
        selectedInterests.size >= MIN_ONBOARDING_INTERESTS
    }

    val canAdvanceCurrentStep = when (currentStep) {
        OnboardingStep.NAME -> isNameValid
        OnboardingStep.BIRTH_DATE -> isBirthDateValid
        OnboardingStep.GENDER -> isGenderValid
        OnboardingStep.DATING_PREFERENCE -> isPreferenceValid
        OnboardingStep.LOCATION -> isLocationValid
        OnboardingStep.INTERESTS -> isInterestsValid
        OnboardingStep.BIO -> true
        OnboardingStep.PHOTO -> true
        OnboardingStep.PREVIEW -> true
    }

    fun navigateStepBack() {
        if (isSaving) return
        hasUserNavigatedSteps = true
        if (returnToPreviewAfterEdit) {
            returnToPreviewAfterEdit = false
            currentStep = OnboardingStep.PREVIEW
            return
        }
        val prevIdx = currentStep.ordinal - 1
        if (prevIdx >= 0) {
            currentStep = OnboardingStep.entries[prevIdx]
        }
    }

    BackHandler(enabled = currentStep.stepNumber > 1 && !isSaving) {
        navigateStepBack()
    }

    fun advanceStep(skipBio: Boolean = false) {
        if (isSaving) return
        val effectiveBio = if (skipBio) "" else bio
        if (skipBio) {
            bio = ""
        }
        val completedStepNumber = if (returnToPreviewAfterEdit) {
            maxOf(currentStep.stepNumber, OnboardingStep.PHOTO.stepNumber)
        } else {
            currentStep.stepNumber
        }
        onSaveStepProgress(
            completedStepNumber,
            name.trim(),
            effectiveUsername,
            birthDate.trim(),
            gender,
            interestedIn,
            city.trim(),
            country.trim(),
            selectedInterests.toList(),
            effectiveBio.trim(),
            pickedPhotoUri,
            clearPhoto
        ) { ok ->
            if (ok) {
                hasUserNavigatedSteps = true
                // Clear local Uri once uploaded in Step 8 so we don't re-upload redundantly
                if (currentStep == OnboardingStep.PHOTO && pickedPhotoUri != null) {
                    pickedPhotoUri = null
                }
                if (returnToPreviewAfterEdit) {
                    returnToPreviewAfterEdit = false
                    currentStep = OnboardingStep.PREVIEW
                } else {
                    val nextIdx = currentStep.ordinal + 1
                    if (nextIdx < OnboardingStep.entries.size) {
                        currentStep = OnboardingStep.entries[nextIdx]
                    }
                }
            }
        }
    }

    if (showDatePicker) {
        val defaultAdultMillis = remember {
            java.util.Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                add(java.util.Calendar.YEAR, -22)
            }.timeInMillis
        }
        val maxUtcMillis = remember { System.currentTimeMillis() }
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = parseSetupBirthDateMillis(birthDate) ?: defaultAdultMillis,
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
                    Text("Confirm")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDatePicker = false }) {
                    Text("Cancel")
                }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showLocationRationale) {
        AlertDialog(
            onDismissRequest = { showLocationRationale = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.primary,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { SparkMeetDialogTitle("Use Approximate Location?") },
            text = {
                Text(
                    "SparkMeet only checks your coarse device location once to auto-fill your City and Country. " +
                        "You can also enter them manually without granting location permission."
                )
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
                    ),
                    modifier = Modifier.testTag("location_rationale_allow_button")
                ) {
                    Text("Continue", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showLocationRationale = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
                    modifier = Modifier.testTag("location_rationale_cancel_button")
                ) {
                    Text("Enter Manually")
                }
            }
        )
    }

    if (showCameraRationale) {
        AlertDialog(
            onDismissRequest = { showCameraRationale = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.primary,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            title = { SparkMeetDialogTitle("Allow Camera Access?") },
            text = {
                Text(
                    "SparkMeet needs camera permission only when you choose to take a new profile photo. " +
                        "You can also pick from your gallery or use your Golden Avatar instead."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showCameraRationale = false
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.testTag("camera_rationale_allow_button")
                ) {
                    Text("Allow Camera", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showCameraRationale = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.secondary),
                    modifier = Modifier.testTag("camera_rationale_cancel_button")
                ) {
                    Text("Not Now")
                }
            }
        )
    }

    if (showEditStepSheet) {
        ModalBottomSheet(
            onDismissRequest = { showEditStepSheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .testTag("setup_edit_sheet")
            ) {
                Text(
                    text = "Jump to Section",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Pick any section to edit, then save to return to your preview.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(14.dp))

                OnboardingStep.entries.filter { it != OnboardingStep.PREVIEW }.forEach { step ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                showEditStepSheet = false
                                returnToPreviewAfterEdit = true
                                hasUserNavigatedSteps = true
                                currentStep = step
                            }
                            .testTag("setup_edit_jump_${step.stepNumber}")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        ) {
                            Text(
                                text = "${step.stepNumber}. ${step.label}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit ${step.label}",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("profile_setup_screen"),
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 16.dp, vertical = 10.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (currentStep.stepNumber > 1) {
                            IconButton(
                                onClick = { navigateStepBack() },
                                enabled = !isSaving,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("setup_back_button")
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "Previous step",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                        }
                        SparkMeetWordmark(
                            badgeSize = 26.dp,
                            fontSize = 18.sp
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline)
                    ) {
                        Text(
                            text = "Step ${currentStep.stepNumber} of ${OnboardingStep.entries.size}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                                .testTag("setup_step_indicator")
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                LinearProgressIndicator(
                    progress = { currentStep.stepNumber.toFloat() / OnboardingStep.entries.size.toFloat() },
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .testTag("setup_progress_bar")
                )
            }
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.background,
                tonalElevation = 2.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                        .widthIn(max = 600.dp)
                ) {
                    when (currentStep) {
                        OnboardingStep.NAME,
                        OnboardingStep.BIRTH_DATE,
                        OnboardingStep.GENDER,
                        OnboardingStep.DATING_PREFERENCE,
                        OnboardingStep.LOCATION,
                        OnboardingStep.INTERESTS -> {
                            AnimatedVisibility(visible = canAdvanceCurrentStep) {
                                SparkPrimaryButton(
                                    text = if (returnToPreviewAfterEdit) "Save & Return to Preview" else "Next",
                                    isLoading = isSaving,
                                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                                    onClick = { advanceStep() },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("setup_next_button")
                                )
                            }
                            if (!canAdvanceCurrentStep) {
                                val hint = when (currentStep) {
                                    OnboardingStep.NAME -> "Enter your name (min 2 characters) to continue"
                                    OnboardingStep.BIRTH_DATE -> "Select a birthday (18+ required) to continue"
                                    OnboardingStep.GENDER -> "Choose an option to continue"
                                    OnboardingStep.DATING_PREFERENCE -> "Select who you'd like to meet to continue"
                                    OnboardingStep.LOCATION -> "Enter both City and Country to continue"
                                    OnboardingStep.INTERESTS -> "Pick at least $MIN_ONBOARDING_INTERESTS interests to continue"
                                    else -> ""
                                }
                                Text(
                                    text = hint,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .align(Alignment.CenterHorizontally)
                                        .padding(vertical = 12.dp)
                                        .testTag("setup_step_requirement_hint")
                                )
                            }
                        }

                        OnboardingStep.BIO -> {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                OutlinedButton(
                                    onClick = { advanceStep(skipBio = true) },
                                    enabled = !isSaving,
                                    shape = RoundedCornerShape(16.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 50.dp)
                                        .testTag("setup_skip_button")
                                ) {
                                    Text("Skip", fontWeight = FontWeight.SemiBold)
                                }
                                SparkPrimaryButton(
                                    text = if (returnToPreviewAfterEdit) "Save Bio" else "Next",
                                    isLoading = isSaving,
                                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                                    onClick = { advanceStep(skipBio = false) },
                                    modifier = Modifier
                                        .weight(1.4f)
                                        .testTag("setup_next_button")
                                )
                            }
                        }

                        OnboardingStep.PHOTO -> {
                            val hasPhoto = pickedPhotoUri != null || (!clearPhoto && currentUser.primaryPhotoUrl.isNotBlank())
                            SparkPrimaryButton(
                                text = when {
                                    returnToPreviewAfterEdit -> "Save Look"
                                    hasPhoto -> "Next"
                                    else -> "Continue with Golden Avatar"
                                },
                                isLoading = isSaving,
                                icon = Icons.AutoMirrored.Filled.ArrowForward,
                                onClick = { advanceStep() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_next_button")
                            )
                        }

                        OnboardingStep.PREVIEW -> {
                            SparkPrimaryButton(
                                text = "Finish & Start Matching",
                                isLoading = isSaving,
                                icon = Icons.Default.Check,
                                onClick = {
                                    onCompleteProfile(
                                        name.trim(),
                                        effectiveUsername,
                                        city.trim(),
                                        country.trim(),
                                        bio.trim(),
                                        selectedInterests.toList(),
                                        currentUser.occupation,
                                        currentUser.education,
                                        pickedPhotoUri,
                                        gender,
                                        birthDate.trim(),
                                        interestedIn,
                                        clearPhoto
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("setup_complete_button")
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            contentAlignment = Alignment.TopCenter,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 600.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 14.dp)
            ) {
                AnimatedContent(
                    targetState = currentStep,
                    label = "onboarding_step_content"
                ) { step ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        when (step) {
                            OnboardingStep.NAME -> {
                                Step1NameContent(
                                    name = name,
                                    onNameChange = {
                                        name = it
                                        nameEdited = true
                                    },
                                    isNameValid = isNameValid,
                                    onSubmitNext = { if (isNameValid) advanceStep() }
                                )
                            }

                            OnboardingStep.BIRTH_DATE -> {
                                Step2BirthDateContent(
                                    birthDate = birthDate,
                                    onOpenDatePicker = { showDatePicker = true }
                                )
                            }

                            OnboardingStep.GENDER -> {
                                Step3GenderContent(
                                    selectedGender = gender,
                                    onSelectGender = { gender = it }
                                )
                            }

                            OnboardingStep.DATING_PREFERENCE -> {
                                Step4DatingPreferenceContent(
                                    selectedPreference = interestedIn,
                                    onSelectPreference = { interestedIn = it }
                                )
                            }

                            OnboardingStep.LOCATION -> {
                                Step5LocationContent(
                                    city = city,
                                    country = country,
                                    isResolvingLocation = isResolvingLocation,
                                    onCityChange = { city = it },
                                    onCountryChange = { country = it },
                                    onUseCurrentLocationClick = {
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.ACCESS_COARSE_LOCATION
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            fetchCoarseLocation()
                                        } else {
                                            showLocationRationale = true
                                        }
                                    }
                                )
                            }

                            OnboardingStep.INTERESTS -> {
                                Step6InterestsContent(
                                    selectedInterests = selectedInterests,
                                    onToggleInterest = { interest ->
                                        selectedInterests = if (interest in selectedInterests) {
                                            selectedInterests - interest
                                        } else {
                                            selectedInterests + interest
                                        }
                                    }
                                )
                            }

                            OnboardingStep.BIO -> {
                                Step7BioContent(
                                    bio = bio,
                                    onBioChange = { bio = it }
                                )
                            }

                            OnboardingStep.PHOTO -> {
                                Step8PhotoContent(
                                    gender = gender,
                                    existingPhotoUrl = currentUser.primaryPhotoUrl,
                                    pickedPhotoUri = pickedPhotoUri,
                                    clearPhoto = clearPhoto,
                                    onChooseFromGallery = {
                                        photoPickerLauncher.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    },
                                    onTakePhoto = {
                                        val granted = ContextCompat.checkSelfPermission(
                                            context,
                                            Manifest.permission.CAMERA
                                        ) == PackageManager.PERMISSION_GRANTED
                                        if (granted) {
                                            launchCameraCapture()
                                        } else {
                                            showCameraRationale = true
                                        }
                                    },
                                    onUseGoldenAvatar = {
                                        pickedPhotoUri = null
                                        clearPhoto = true
                                    }
                                )
                            }

                            OnboardingStep.PREVIEW -> {
                                val computedAge = calculateAgeFromBirthDate(birthDate) ?: currentUser.age
                                val previewUser = currentUser.copy(
                                    name = name.trim(),
                                    username = effectiveUsername,
                                    birthDate = birthDate.trim(),
                                    age = computedAge,
                                    gender = gender,
                                    interestedIn = interestedIn,
                                    city = city.trim(),
                                    country = country.trim(),
                                    bio = bio.trim(),
                                    interests = selectedInterests.toList(),
                                    photoUrl = if (clearPhoto) "" else currentUser.primaryPhotoUrl,
                                    profileImage = if (clearPhoto) "" else currentUser.profileImage,
                                    photoUrls = if (clearPhoto) emptyList() else currentUser.photoUrls
                                )
                                Step9PreviewContent(
                                    previewUser = previewUser,
                                    previewPhotoUri = pickedPhotoUri,
                                    onEditDetails = { showEditStepSheet = true }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun deriveDefaultUsername(name: String, email: String, uid: String): String {
    val fromName = name.lowercase().replace(Regex("[^a-z0-9]"), "").take(14)
    if (fromName.length >= 2) return fromName
    val fromEmail = email.substringBefore("@").lowercase().replace(Regex("[^a-z0-9]"), "").take(14)
    if (fromEmail.length >= 2) return fromEmail
    val suffix = uid.lowercase().filter { it.isLetterOrDigit() }.take(6).ifBlank { "member" }
    return "spark_$suffix"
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
