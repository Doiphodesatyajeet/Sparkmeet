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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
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
import com.example.ui.theme.BrandMasterPurple

/**
 * Master Matang Connect app logo mark inside the official #5D20C3 brand badge.
 * Matches the Android launcher adaptive icon and Play Store icon artwork identically.
 */
@Composable
fun SparkMeetLogoBadge(
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    cornerRadius: Dp = (size * 0.28f),
    shape: Shape = RoundedCornerShape(cornerRadius),
    contentDescription: String? = "Matang Connect Logo"
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(BrandMasterPurple)
            .border(
                width = 1.dp,
                color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f),
                shape = shape
            )
            .padding(size * 0.14f)
            .testTag("sparkmeet_logo_badge")
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_matang_connect_mark_white),
            contentDescription = contentDescription,
            contentScale = ContentScale.Fit,
            colorFilter = ColorFilter.tint(Color.White),
            modifier = Modifier.fillMaxSize()
        )
    }
}

/**
 * Transparent-background Matang Connect logo mark variant that adapts cleanly to both Light Mode and Dark Mode.
 */
@Composable
fun SparkMeetTransparentLogo(
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
    tint: Color = MaterialTheme.colorScheme.primary,
    contentDescription: String? = "Matang Connect"
) {
    Image(
        painter = painterResource(id = R.drawable.img_matang_connect_mark_white),
        contentDescription = contentDescription,
        contentScale = ContentScale.Fit,
        colorFilter = ColorFilter.tint(tint),
        modifier = modifier
            .size(size)
            .testTag("sparkmeet_transparent_logo")
    )
}

/**
 * Full Matang Connect brand lockup combining the master logo badge and the "Matang Connect" wordmark.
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
            val brandTitle = stringResource(R.string.app_name)
            Text(
                text = buildAnnotatedString {
                    if (brandTitle.equals("Matang Connect", ignoreCase = true)) {
                        withStyle(
                            SpanStyle(
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.ExtraBold
                            )
                        ) {
                            append("Matang")
                        }
                        withStyle(
                            SpanStyle(
                                color = MaterialTheme.colorScheme.onBackground,
                                fontWeight = FontWeight.Bold
                            )
                        ) {
                            append(" Connect")
                        }
                    } else {
                        withStyle(
                            SpanStyle(
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.ExtraBold
                            )
                        ) {
                            append(brandTitle)
                        }
                    }
                },
                fontSize = fontSize,
                letterSpacing = (-0.4).sp,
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
 * Branded loading indicator featuring the master Matang Connect logo mark.
 */
@Composable
fun SparkMeetBrandedLoadingView(
    message: String = "Loading Matang Connect...",
    modifier: Modifier = Modifier
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
        modifier = modifier.testTag("sparkmeet_branded_loading")
    ) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                color = MaterialTheme.colorScheme.primary,
                strokeWidth = 3.dp,
                modifier = Modifier.size(72.dp)
            )
            SparkMeetLogoBadge(
                size = 48.dp,
                shape = CircleShape,
                contentDescription = "Matang Connect loading"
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
 * Consistent dialog header using the unified Matang Connect brand emblem.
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
            size = 30.dp,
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
