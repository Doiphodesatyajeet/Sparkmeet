package com.example.ui.screens

import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.example.R
import com.example.data.model.UserProfile
import com.example.ui.theme.BrandMasterPurple
import com.example.ui.theme.BrandPurple
import com.example.ui.theme.BrandPurpleDeep
import com.example.ui.theme.BrandPurpleBright
import com.example.ui.theme.BrandVioletAccent
import com.example.ui.theme.LightOutline
import com.example.ui.theme.LightSurfaceContainer
import com.example.ui.theme.LightSurfaceVariant
import com.example.ui.theme.SparkAmber
import com.example.ui.theme.TextPrimaryLight
import com.example.ui.theme.TextSecondaryLight
import com.example.util.WelcomeCardGenerator
import kotlinx.coroutines.launch

@Composable
fun WelcomeShareCardScreen(
    currentUser: UserProfile,
    onContinueToHome: () -> Unit,
    onShowMessage: (String) -> Unit,
    preloadedAvatarBitmap: Bitmap? = null,
    onLaunchShareIntent: ((Intent) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var loadedAvatarBitmap by remember(currentUser.userId, currentUser.primaryPhotoUrl, preloadedAvatarBitmap) {
        mutableStateOf(preloadedAvatarBitmap)
    }
    var isGeneratingShare by remember { mutableStateOf(false) }

    LaunchedEffect(currentUser.userId, currentUser.primaryPhotoUrl, preloadedAvatarBitmap) {
        if (preloadedAvatarBitmap != null) {
            loadedAvatarBitmap = preloadedAvatarBitmap
        } else if (currentUser.primaryPhotoUrl.isNotBlank()) {
            loadedAvatarBitmap = WelcomeCardGenerator.loadProfileAvatarBitmap(context, currentUser.primaryPhotoUrl)
        } else {
            loadedAvatarBitmap = null
        }
    }

    BackHandler(onBack = onContinueToHome)

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier
            .fillMaxSize()
            .testTag("welcome_share_card_screen")
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp)
                .widthIn(max = 520.dp)
        ) {
            Text(
                text = "Welcome to Matang Connect!",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Your community welcome card is ready. Share it with friends and family on WhatsApp or Instagram.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )

            Spacer(modifier = Modifier.height(20.dp))

            MatangWelcomeShareCard(
                profile = currentUser,
                avatarBitmap = loadedAvatarBitmap,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("welcome_share_card_preview")
            )

            Spacer(modifier = Modifier.height(24.dp))

            Button(
                onClick = {
                    if (isGeneratingShare) return@Button
                    scope.launch {
                        isGeneratingShare = true
                        try {
                            val shareIntent = WelcomeCardGenerator.prepareShareChooserIntent(
                                context = context,
                                profile = currentUser,
                                preloadedAvatar = loadedAvatarBitmap
                            )
                            if (onLaunchShareIntent != null) {
                                onLaunchShareIntent(shareIntent)
                            } else {
                                context.startActivity(shareIntent)
                            }
                        } catch (e: Exception) {
                            onShowMessage(e.message ?: "Unable to share welcome card right now.")
                        } finally {
                            isGeneratingShare = false
                        }
                    }
                },
                enabled = !isGeneratingShare,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BrandMasterPurple,
                    contentColor = Color.White
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .minimumInteractiveComponentSize()
                    .testTag("welcome_card_share_button")
            ) {
                if (isGeneratingShare) {
                    CircularProgressIndicator(
                        color = Color.White,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Preparing Card...",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                } else {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "Share Now",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            TextButton(
                onClick = onContinueToHome,
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .testTag("welcome_card_skip_button")
            ) {
                Text(
                    text = "Skip",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
fun MatangWelcomeShareCard(
    profile: UserProfile,
    avatarBitmap: Bitmap?,
    modifier: Modifier = Modifier
) {
    val cardShape = RoundedCornerShape(26.dp)
    val heroHeight = 166.dp
    val avatarSize = 104.dp

    Surface(
        shape = cardShape,
        color = Color.White,
        border = BorderStroke(1.5.dp, LightOutline),
        modifier = modifier
            .shadow(
                elevation = 16.dp,
                shape = cardShape,
                ambientColor = BrandPurpleDeep.copy(alpha = 0.25f),
                spotColor = BrandMasterPurple.copy(alpha = 0.28f)
            )
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth()
            ) {
                // Purple Hero Banner
                Box(
                    contentAlignment = Alignment.TopCenter,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(heroHeight)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    BrandPurpleDeep,
                                    BrandMasterPurple,
                                    BrandVioletAccent
                                )
                            )
                        )
                        .drawBehind {
                            drawCircle(
                                color = Color.White.copy(alpha = 0.09f),
                                radius = size.width * 0.28f,
                                center = Offset(size.width * 0.92f, size.height * 0.16f)
                            )
                            drawCircle(
                                color = Color.White.copy(alpha = 0.08f),
                                radius = size.width * 0.22f,
                                center = Offset(size.width * 0.08f, size.height * 0.88f)
                            )
                        }
                        .padding(top = 18.dp, start = 20.dp, end = 20.dp)
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(Color.White.copy(alpha = 0.18f))
                                .border(1.dp, Color.White.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                                .padding(7.dp)
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.img_matang_connect_mark_white),
                                contentDescription = "Matang Connect Logo",
                                contentScale = ContentScale.Fit,
                                colorFilter = ColorFilter.tint(Color.White),
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = WelcomeCardGenerator.APP_NAME,
                            color = Color.White,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = (-0.3).sp
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = WelcomeCardGenerator.TAGLINE,
                            color = Color(0xFFF3EEFF),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.testTag("welcome_card_tagline")
                        )
                    }
                }

                // Space for lower half of overlapping avatar
                Spacer(modifier = Modifier.height((avatarSize / 2) + 14.dp))

                Text(
                    text = "WELCOME TO THE COMMUNITY",
                    color = SparkAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.ExtraBold,
                    letterSpacing = 1.sp
                )

                Spacer(modifier = Modifier.height(6.dp))

                Text(
                    text = profile.displayName,
                    color = TextPrimaryLight,
                    fontSize = 23.sp,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(horizontal = 24.dp)
                        .testTag("welcome_card_name")
                )

                Spacer(modifier = Modifier.height(8.dp))

                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = LightSurfaceVariant,
                    border = BorderStroke(1.dp, LightOutline)
                ) {
                    Text(
                        text = profile.displayHandle,
                        color = BrandMasterPurple,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 6.dp)
                            .testTag("welcome_card_username")
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Community message box
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = LightSurfaceContainer,
                    border = BorderStroke(1.dp, LightOutline),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp)
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                    ) {
                        Text(
                            text = WelcomeCardGenerator.COMMUNITY_MESSAGE,
                            color = BrandPurpleDeep,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.ExtraBold,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.testTag("welcome_card_community_message")
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${WelcomeCardGenerator.APP_NAME} • ${WelcomeCardGenerator.TAGLINE}",
                            color = TextSecondaryLight,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Join CTA Pill
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .padding(horizontal = 32.dp)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(999.dp))
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(BrandMasterPurple, BrandPurpleBright)
                            )
                        )
                        .padding(vertical = 11.dp, horizontal = 20.dp)
                ) {
                    Text(
                        text = WelcomeCardGenerator.CTA_LABEL,
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.testTag("welcome_card_cta")
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                Text(
                    text = WelcomeCardGenerator.PLAY_STORE_URL,
                    color = TextSecondaryLight,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    lineHeight = 15.sp,
                    modifier = Modifier
                        .padding(horizontal = 22.dp)
                        .testTag("welcome_card_play_store_link")
                )

                Spacer(modifier = Modifier.height(20.dp))
            }

            // Overlapping Circular Profile Avatar
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = heroHeight - (avatarSize / 2))
                    .size(avatarSize)
                    .shadow(10.dp, CircleShape)
                    .clip(CircleShape)
                    .background(Color.White)
                    .border(4.dp, Color.White, CircleShape)
                    .border(1.5.dp, LightOutline, CircleShape)
                    .padding(4.dp)
            ) {
                WelcomeCardAvatar(
                    profile = profile,
                    avatarBitmap = avatarBitmap,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun WelcomeCardAvatar(
    profile: UserProfile,
    avatarBitmap: Bitmap?,
    modifier: Modifier = Modifier
) {
    var asyncPhotoReady by remember(profile.primaryPhotoUrl) { mutableStateOf(false) }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(CircleShape)
            .background(
                Brush.linearGradient(
                    colors = listOf(BrandPurple, BrandPurpleDeep)
                )
            )
    ) {
        if (avatarBitmap != null) {
            Image(
                bitmap = avatarBitmap.asImageBitmap(),
                contentDescription = "${profile.displayName} profile photo",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("welcome_card_photo_avatar")
            )
        } else {
            // Default premium purple avatar (always visible if no uploaded photo or while loading/on error)
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .border(1.5.dp, Color.White.copy(alpha = 0.35f), CircleShape)
                    .testTag("welcome_card_default_avatar")
            ) {
                Icon(
                    imageVector = Icons.Default.Person,
                    contentDescription = "${profile.displayName} avatar",
                    tint = Color.White,
                    modifier = Modifier.size(48.dp)
                )
            }

            if (profile.primaryPhotoUrl.isNotBlank()) {
                AsyncImage(
                    model = profile.primaryPhotoUrl,
                    contentDescription = "${profile.displayName} profile photo",
                    contentScale = ContentScale.Crop,
                    onSuccess = { asyncPhotoReady = true },
                    onError = { asyncPhotoReady = false },
                    modifier = Modifier
                        .fillMaxSize()
                        .then(
                            if (asyncPhotoReady) Modifier.testTag("welcome_card_photo_avatar") else Modifier
                        )
                )
            }
        }
    }
}
