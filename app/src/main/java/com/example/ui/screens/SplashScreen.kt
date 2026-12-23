package com.example.ui.screens

import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.components.SparkMeetLogoBadge
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.SecondaryGold
import com.example.ui.theme.SecondaryText
import kotlinx.coroutines.delay

@Composable
fun SplashScreen(
    isAuthCheckCompleted: Boolean,
    onContinue: () -> Unit
) {
    val infiniteTransition = rememberInfiniteTransition(label = "splash_pulse")
    val logoScale by infiniteTransition.animateFloat(
        initialValue = 0.95f,
        targetValue = 1.05f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "logo_scale"
    )

    LaunchedEffect(isAuthCheckCompleted) {
        if (isAuthCheckCompleted) {
            delay(350L)
            onContinue()
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .background(PrimaryBackground)
            .testTag("splash_screen")
    ) {
        // Subtle radial champagne glow behind the interlocking hearts emblem
        Box(
            modifier = Modifier
                .size(280.dp)
                .background(
                    Brush.radialGradient(
                        colors = listOf(
                            PrimaryGold.copy(alpha = 0.16f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            SparkMeetLogoBadge(
                size = 118.dp,
                cornerRadius = 32.dp,
                contentDescription = "SparkMeet Logo",
                modifier = Modifier.scale(logoScale)
            )
            Spacer(modifier = Modifier.height(26.dp))
            Text(
                text = stringResource(R.string.app_name),
                style = MaterialTheme.typography.displaySmall,
                color = MaterialTheme.colorScheme.onBackground,
                letterSpacing = (-0.5).sp
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.tagline_social),
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryGold,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.4.sp
            )
        }

        Text(
            text = "PRIVATE DATING • GENUINE MATCHES",
            style = MaterialTheme.typography.labelSmall,
            color = SecondaryText.copy(alpha = 0.7f),
            letterSpacing = 1.6.sp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 28.dp)
        )
    }
}
