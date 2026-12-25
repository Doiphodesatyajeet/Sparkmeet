package com.example.ads

import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.AdSize
import com.google.android.gms.ads.AdView
import com.google.android.gms.ads.LoadAdError

private const val TAG = "BannerAdView"

@Composable
fun AdaptiveBannerAdView(
    isPremium: Boolean,
    modifier: Modifier = Modifier,
    isAdAllowed: Boolean = !isPremium
) {
    val context = LocalContext.current
    val adMobManager = remember(context) { AdMobManager.getInstance(context) }
    val entitlementStatus by adMobManager.entitlementStatusFlow.collectAsStateWithLifecycle()
    val canDisplayAd = !isPremium && isAdAllowed && entitlementStatus == AdEntitlementStatus.FREE

    var adViewInstance by remember { mutableStateOf<AdView?>(null) }
    var isAdLoaded by remember { mutableStateOf(false) }

    DisposableEffect(canDisplayAd) {
        if (!canDisplayAd) {
            try {
                adViewInstance?.destroy()
                adViewInstance = null
                isAdLoaded = false
            } catch (e: Exception) {
                Log.e(TAG, "Error destroying Banner AdView on entitlement change", e)
            }
        }
        onDispose {}
    }

    if (!canDisplayAd) return

    val displayMetrics = context.resources.displayMetrics
    val adWidthPixels = displayMetrics.widthPixels
    val density = if (displayMetrics.density > 0) displayMetrics.density else 1f
    val calculatedWidth = (adWidthPixels / density).toInt()
    val adWidth = if (calculatedWidth > 0) calculatedWidth else 360
    val adSize = AdSize.getCurrentOrientationAnchoredAdaptiveBannerAdSize(context, adWidth)

    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> adViewInstance?.resume()
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> adViewInstance?.pause()
                androidx.lifecycle.Lifecycle.Event.ON_DESTROY -> {
                    try {
                        adViewInstance?.destroy()
                        adViewInstance = null
                    } catch (e: Exception) {
                        Log.e(TAG, "Error destroying Banner AdView", e)
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            try {
                adViewInstance?.destroy()
                adViewInstance = null
                Log.d(TAG, "Banner AdView destroyed on dispose")
            } catch (e: Exception) {
                Log.e(TAG, "Error destroying Banner AdView", e)
            }
        }
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxWidth()
            .wrapContentHeight()
            .padding(vertical = 4.dp)
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                AdView(ctx).apply {
                    setAdSize(adSize)
                    adUnitId = AdMobManager.BANNER_AD_UNIT_ID
                    adListener = object : AdListener() {
                        override fun onAdLoaded() {
                            if (!adMobManager.isAdLoadingAllowed() || isPremium || !isAdAllowed ||
                                adMobManager.currentEntitlementStatus() != AdEntitlementStatus.FREE
                            ) {
                                isAdLoaded = false
                                try {
                                    destroy()
                                } catch (_: Exception) {}
                                if (adViewInstance === this@apply) {
                                    adViewInstance = null
                                }
                                return
                            }
                            isAdLoaded = true
                            Log.i(TAG, "[SPARK][ADS] LOAD_SUCCESS type=Banner")
                            Log.i(TAG, "[SPARK][ADS] AD_READY type=Banner")
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            isAdLoaded = false
                            Log.e(TAG, "[SPARK][ADS] LOAD_FAILED type=Banner code=${error.code}, message=${error.message}")
                        }

                        override fun onAdOpened() {
                            Log.i(TAG, "[SPARK][ADS] AD_SHOW type=Banner")
                        }

                        override fun onAdClicked() {
                            Log.d(TAG, "[SPARK][ADS] AD_CLICKED type=Banner")
                        }

                        override fun onAdClosed() {
                            Log.d(TAG, "[SPARK][ADS] AD_CLOSED type=Banner")
                        }
                    }
                    try {
                        if (adMobManager.isAdLoadingAllowed() && !isPremium && isAdAllowed) {
                            loadAd(AdRequest.Builder().build())
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Exception loading banner ad", e)
                    }
                    adViewInstance = this
                }
            },
            update = { adView ->
                if (!canDisplayAd) {
                    try {
                        adView.destroy()
                        if (adViewInstance === adView) {
                            adViewInstance = null
                        }
                    } catch (e: Exception) {
                        Log.e(TAG, "Error destroying Banner AdView in update", e)
                    }
                }
            }
        )
    }
}
