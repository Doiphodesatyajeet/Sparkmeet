package com.example.ads

import android.graphics.Typeface
import android.util.Log
import android.view.Gravity
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdView

@Composable
fun NativeAdCardView(
    isPremium: Boolean,
    modifier: Modifier = Modifier,
    isAdAllowed: Boolean = !isPremium
) {
    val context = LocalContext.current
    val manager = remember(context) { AdMobManager.getInstance(context) }
    val entitlementStatus by manager.entitlementStatusFlow.collectAsStateWithLifecycle()
    val canDisplayAd = !isPremium && isAdAllowed && entitlementStatus == AdEntitlementStatus.FREE

    var nativeAdState by remember { mutableStateOf<NativeAd?>(null) }
    var isFailed by remember { mutableStateOf(false) }

    val surfaceColor = MaterialTheme.colorScheme.surface
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface
    val secondaryTextColor = MaterialTheme.colorScheme.onSurfaceVariant
    val primaryColor = MaterialTheme.colorScheme.primary
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary
    val outlineColor = MaterialTheme.colorScheme.outline

    DisposableEffect(canDisplayAd) {
        if (!canDisplayAd) {
            try {
                nativeAdState?.destroy()
                nativeAdState = null
            } catch (e: Exception) {
                Log.e("NativeAdCardView", "Error destroying native ad", e)
            }
            return@DisposableEffect onDispose {}
        }
        var disposed = false
        isFailed = false
        manager.loadNativeAd(
            onAdLoaded = { ad ->
                if (!disposed && !isPremium && isAdAllowed && manager.isAdLoadingAllowed()) {
                    nativeAdState = ad
                } else {
                    try { ad.destroy() } catch (_: Exception) {}
                }
            },
            onAdFailed = {
                if (!disposed) isFailed = true
            }
        )
        onDispose {
            disposed = true
            try {
                nativeAdState?.destroy()
                nativeAdState = null
            } catch (e: Exception) {
                Log.e("NativeAdCardView", "Error destroying native ad", e)
            }
        }
    }

    if (!canDisplayAd || isFailed) return

    val nativeAd = nativeAdState

    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = surfaceColor),
        border = BorderStroke(1.dp, outlineColor.copy(alpha = 0.7f)),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp)
            .testTag("native_ad_card")
    ) {
        if (nativeAd == null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .padding(16.dp)
            ) {
                CircularProgressIndicator(color = primaryColor, modifier = Modifier.size(22.dp))
            }
        } else {
            val bgArgb = surfaceColor.toArgb()
            val titleArgb = onSurfaceColor.toArgb()
            val bodyArgb = secondaryTextColor.toArgb()
            val accentArgb = primaryColor.toArgb()
            val onAccentArgb = onPrimaryColor.toArgb()

            AndroidView(
                modifier = Modifier.fillMaxWidth(),
                factory = { ctx ->
                    val nativeAdView = NativeAdView(ctx)
                    val container = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(36, 30, 36, 30)
                        setBackgroundColor(bgArgb)
                    }

                    val headerRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }

                    val adBadge = TextView(ctx).apply {
                        text = "SPONSORED"
                        textSize = 9f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(onAccentArgb)
                        setBackgroundColor(accentArgb)
                        setPadding(12, 4, 12, 4)
                    }

                    val iconView = ImageView(ctx).apply {
                        layoutParams = LinearLayout.LayoutParams(76, 76).apply {
                            setMargins(16, 0, 16, 0)
                        }
                    }

                    val headlineView = TextView(ctx).apply {
                        textSize = 15f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(titleArgb)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        )
                    }

                    headerRow.addView(adBadge)
                    headerRow.addView(iconView)
                    headerRow.addView(headlineView)

                    val bodyView = TextView(ctx).apply {
                        textSize = 13f
                        setTextColor(bodyArgb)
                        setPadding(0, 14, 0, 14)
                        maxLines = 2
                    }

                    val ctaButton = Button(ctx).apply {
                        setBackgroundColor(accentArgb)
                        setTextColor(onAccentArgb)
                        textSize = 13f
                        setTypeface(null, Typeface.BOLD)
                        setPadding(18, 10, 18, 10)
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply {
                            setMargins(0, 6, 0, 0)
                        }
                    }

                    container.addView(headerRow)
                    container.addView(bodyView)
                    container.addView(ctaButton)
                    nativeAdView.addView(container)

                    nativeAdView.headlineView = headlineView
                    nativeAdView.bodyView = bodyView
                    nativeAdView.callToActionView = ctaButton
                    nativeAdView.iconView = iconView

                    headlineView.text = nativeAd.headline
                    bodyView.text = nativeAd.body ?: ""
                    ctaButton.text = nativeAd.callToAction ?: "Learn More"
                    nativeAd.icon?.let { iconView.setImageDrawable(it.drawable) }

                    nativeAdView.setNativeAd(nativeAd)
                    nativeAdView
                },
                update = { view ->
                    (view.headlineView as? TextView)?.setTextColor(titleArgb)
                    (view.bodyView as? TextView)?.setTextColor(bodyArgb)
                    (view.callToActionView as? Button)?.apply {
                        setBackgroundColor(accentArgb)
                        setTextColor(onAccentArgb)
                    }
                    view.getChildAt(0)?.setBackgroundColor(bgArgb)
                }
            )
        }
    }
}
