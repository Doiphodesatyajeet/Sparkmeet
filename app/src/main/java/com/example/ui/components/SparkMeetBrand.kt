package com.example.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.CardBackground
import com.example.ui.theme.LuxuryDisplayFontFamily
import com.example.ui.theme.PrimaryBackground
import com.example.ui.theme.PrimaryGold
import com.example.ui.theme.PrimaryText
import com.example.ui.theme.SecondaryGold

/**
 * Master SparkMeet app logo mark: interlocking Royal Gold hearts inside a deep matte black
 * obsidian emblem bordered with brushed champagne gold.
 */
@Composable
fun SparkMeetLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    cornerRadius: Dp = (size * 0.28f),
    shape: Shape = RoundedCornerShape(cornerRadius),
    contentDescription: String? = "SparkMeet Logo"
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    colors = listOf(CardBackground, PrimaryBackground)
                )
            )
            .border(
                width = 1.25.dp,
                brush = Brush.linearGradient(
                    colors = listOf(SecondaryGold.copy(alpha = 0.85f), PrimaryGold.copy(alpha = 0.45f))
                ),
                shape = shape
            )
            .padding(size * 0.14f)
            .testTag("sparkmeet_logo_badge")
    ) {
        Image(
            painter = painterResource(id = R.drawable.ic_sparkmeet_emblem),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * Transparent-background SparkMeet interlocking gold hearts mark for dark & elevated luxury surfaces.
 */
@Composable
fun SparkMeetTransparentLogo(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
    contentDescription: String? = "SparkMeet"
) {
    Image(
        painter = painterResource(id = R.drawable.ic_sparkmeet_emblem),
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        modifier = modifier
            .size(size)
            .testTag("sparkmeet_transparent_logo")
    )
}

/**
 * Full SparkMeet brand lockup combining the interlocking hearts emblem and editorial gold wordmark.
 */
@Composable
fun SparkMeetWordmark(
    modifier: Modifier = Modifier,
    badgeSize: Dp = 36.dp,
    fontSize: TextUnit = 22.sp,
    subtitle: String? = null,
    useTransparentLogo: Boolean = false
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.testTag("sparkmeet_wordmark")
    ) {
        if (useTransparentLogo) {
            SparkMeetTransparentLogo(size = badgeSize, contentDescription = null)
        } else {
            SparkMeetLogoBadge(size = badgeSize, contentDescription = null)
        }
        Spacer(modifier = Modifier.width(10.dp))
        Column(verticalArrangement = Arrangement.Center) {
            val brandTitle = stringResource(R.string.app_name).ifBlank { "SparkMeet" }
            val sparkLen = if (brandTitle.startsWith("Spark", ignoreCase = true)) 5 else brandTitle.length
            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            color = PrimaryText,
                            fontFamily = LuxuryDisplayFontFamily,
                            fontWeight = FontWeight.Bold
                        )
                    ) {
                        append(brandTitle.substring(0, sparkLen))
                    }
                    if (sparkLen < brandTitle.length) {
                        withStyle(
                            SpanStyle(
                                color = SecondaryGold,
                                fontFamily = LuxuryDisplayFontFamily,
                                fontWeight = FontWeight.Bold
                            )
                        ) {
                            append(brandTitle.substring(sparkLen))
                        }
                    }
                },
                fontSize = fontSize,
                letterSpacing = (-0.2).sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Branded loading indicator featuring the master SparkMeet emblem.
 */
@Composable
fun SparkMeetBrandedLoadingView(
    message: String = "Loading SparkMeet...",
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.testTag("sparkmeet_branded_loading")
    ) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                color = SecondaryGold,
                trackColor = CardBackground,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(74.dp)
            )
            SparkMeetLogoBadge(
                size = 50.dp,
                shape = CircleShape,
                contentDescription = "SparkMeet loading"
            )
        }
        if (message.isNotBlank()) {
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

/**
 * Consistent dialog header using the unified SparkMeet brand emblem.
 */
@Composable
fun SparkMeetDialogTitle(
    title: String,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
    ) {
        SparkMeetLogoBadge(
            size = 32.dp,
            contentDescription = null
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
