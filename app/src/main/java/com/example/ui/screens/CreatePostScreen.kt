package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.data.model.SOCIAL_INTEREST_OPTIONS
import com.example.data.model.UserProfile
import com.example.ui.components.InterestChip
import com.example.ui.components.ProfileAvatar
import com.example.ui.components.SparkPrimaryButton

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CreatePostScreen(
    currentUser: UserProfile,
    isPublishing: Boolean,
    onBack: () -> Unit,
    onPublishPost: (caption: String, imageUri: Uri?, tags: List<String>) -> Unit,
    onShowMessage: (String) -> Unit
) {
    var caption by remember { mutableStateOf("") }
    var selectedImageUri by remember { mutableStateOf<Uri?>(null) }
    var selectedTags by remember { mutableStateOf(setOf<String>()) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) selectedImageUri = uri
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Create Post") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.minimumInteractiveComponentSize()) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                }
            )
        },
        modifier = Modifier.testTag("create_post_screen")
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
                .widthIn(max = 600.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatar(
                    photoUrl = currentUser.primaryPhotoUrl,
                    contentDescription = currentUser.displayName,
                    size = 44.dp
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = currentUser.displayName,
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = currentUser.displayLocation.ifBlank { "Matang Connect Community" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            OutlinedTextField(
                value = caption,
                onValueChange = { if (it.length <= 1000) caption = it },
                placeholder = { Text("Share an update, hobby, question, or moment with friends...") },
                minLines = 4,
                maxLines = 8,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("create_post_caption_input")
            )

            Spacer(modifier = Modifier.height(14.dp))

            if (selectedImageUri != null) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    AsyncImage(
                        model = selectedImageUri,
                        contentDescription = "Selected post photo",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp)
                            .clip(RoundedCornerShape(18.dp))
                    )
                    FilledIconButton(
                        onClick = { selectedImageUri = null },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Remove photo")
                    }
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            OutlinedButton(
                onClick = {
                    imagePicker.launch(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                    )
                },
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("create_post_photo_button")
            ) {
                Icon(Icons.Outlined.Image, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (selectedImageUri == null) "Add Photo" else "Change Photo")
            }

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "Topics (optional, up to 3)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SOCIAL_INTEREST_OPTIONS.take(10).forEach { tag ->
                    val isSelected = tag in selectedTags
                    InterestChip(
                        label = tag,
                        selected = isSelected,
                        onClick = {
                            selectedTags = if (isSelected) {
                                selectedTags - tag
                            } else if (selectedTags.size < 3) {
                                selectedTags + tag
                            } else {
                                onShowMessage("You can select up to 3 topics per post.")
                                selectedTags
                            }
                        }
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            SparkPrimaryButton(
                text = "Publish Post",
                isLoading = isPublishing,
                onClick = {
                    if (caption.trim().isBlank() && selectedImageUri == null) {
                        onShowMessage("Write a caption or add a photo before publishing.")
                    } else {
                        onPublishPost(caption, selectedImageUri, selectedTags.toList())
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("publish_post_button")
            )
        }
    }
}
