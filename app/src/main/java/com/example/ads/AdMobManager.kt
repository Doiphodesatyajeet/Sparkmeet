package com.example.ads

import android.app.Activity
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.VideoOptions
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.rewardedinterstitial.RewardedInterstitialAd
import com.google.android.gms.ads.rewardedinterstitial.RewardedInterstitialAdLoadCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

enum class AdState {
    NOT_AVAILABLE,
    LOADING,
    READY,
    SHOWING,
    FAILED
}

enum class RewardedAdState {
    AD_READY,
    AD_LOADING,
    AD_NOT_AVAILABLE
}

enum class AdSlotType(val typeName: String, val adUnitId: String) {
    BANNER("Banner", AdMobManager.BANNER_AD_UNIT_ID),
    INTERSTITIAL("Interstitial", AdMobManager.INTERSTITIAL_AD_UNIT_ID),
    NATIVE("Native", AdMobManager.NATIVE_AD_UNIT_ID),
    APP_OPEN("AppOpen", AdMobManager.APP_OPEN_AD_UNIT_ID),
    REWARDED("Rewarded", AdMobManager.REWARDED_AD_UNIT_ID),
    REWARDED_INTERSTITIAL("RewardedInterstitial", AdMobManager.REWARDED_INTERSTITIAL_AD_UNIT_ID)
}

class AdMobManager private constructor(private val context: Context) {

    companion object {
        private const val TAG = "AdMobManager"
        private const val LOG_PREFIX = "[SPARK][ADS]"
        private const val PREFS_NAME = "admob_prefs"
        private const val KEY_LAST_APP_OPEN_AD_TIME = "last_app_open_ad_time"
        private const val FOUR_HOURS_MS = 4 * 3600 * 1000L
        private const val INTERSTITIAL_COOLDOWN_MS = 90 * 1000L
        private const val AD_EXPIRATION_MS = 60 * 60 * 1000L

        // Exact Production AdMob IDs (strictly preserved)
        const val APP_ID = "ca-app-pub-5099694882796983~9510648764"
        const val BANNER_AD_UNIT_ID = "ca-app-pub-5099694882796983/5950677707"
        const val INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-5099694882796983/2665772880"
        const val NATIVE_AD_UNIT_ID = "ca-app-pub-5099694882796983/5879093730"
        const val APP_OPEN_AD_UNIT_ID = "ca-app-pub-5099694882796983/2282629500"
        const val REWARDED_AD_UNIT_ID = "ca-app-pub-5099694882796983/3324514369"
        const val REWARDED_INTERSTITIAL_AD_UNIT_ID = "ca-app-pub-5099694882796983/5534983962"

        @Volatile
        private var instance: AdMobManager? = null

        private fun logAdLoadFailure(type: String, error: LoadAdError, delay: Long = 0L) {
            if (error.code == AdRequest.ERROR_CODE_NO_FILL) {
                Log.i(TAG, "$LOG_PREFIX AD_NO_FILL type=$type code=${error.code}, retryIn=${delay}ms")
            } else {
                Log.w(TAG, "$LOG_PREFIX LOAD_FAILED type=$type code=${error.code}, message=${error.message}, retryIn=${delay}ms")
            }
        }

        fun getInstance(context: Context): AdMobManager {
            return instance ?: synchronized(this) {
                instance ?: AdMobManager(context.applicationContext).also { instance = it }
            }
        }
    }

    private val sharedPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val initExecutor = Executors.newSingleThreadExecutor()

    private val isInitializing = AtomicBoolean(false)
    @Volatile
    private var isInitialized = false
    private var isPremiumUser = false

    private var appOpenAd: AppOpenAd? = null
    private var appOpenAdLoadedTime: Long = 0L

    private var interstitialAd: InterstitialAd? = null
    private var interstitialAdLoadedTime: Long = 0L

    private var rewardedAd: RewardedAd? = null
    private var rewardedAdLoadedTime: Long = 0L

    private var rewardedInterstitialAd: RewardedInterstitialAd? = null
    private var rewardedInterstitialAdLoadedTime: Long = 0L

    private val slotStates = mutableMapOf<AdSlotType, AdState>().apply {
        AdSlotType.entries.forEach { put(it, AdState.NOT_AVAILABLE) }
    }

    private val _rewardedAdState = MutableStateFlow(RewardedAdState.AD_NOT_AVAILABLE)
    val rewardedAdState: StateFlow<RewardedAdState> = _rewardedAdState.asStateFlow()

    private val isAppOpenLoading = AtomicBoolean(false)
    private var appOpenRetryAttempt = 0
    private var appOpenRetryRunnable: Runnable? = null

    private val isInterstitialLoading = AtomicBoolean(false)
    private var interstitialRetryAttempt = 0
    private var interstitialRetryRunnable: Runnable? = null

    private val isRewardedLoading = AtomicBoolean(false)
    private var rewardedRetryAttempt = 0
    private var rewardedRetryRunnable: Runnable? = null

    private val isRewardedInterstitialLoading = AtomicBoolean(false)
    private var rewardedInterstitialRetryAttempt = 0
    private var rewardedInterstitialRetryRunnable: Runnable? = null

    private var interactionCount = 0
    private var lastInterstitialShowTime = 0L

    @Volatile
    private var isShowingFullScreenAd = false

    init {
        registerNetworkCallback()
        initMobileAds()
    }

    fun initialize() {
        initMobileAds()
    }

    @Synchronized
    private fun initMobileAds() {
        if (isInitialized || isPremiumUser) return
        if (isInitializing.compareAndSet(false, true)) {
            initExecutor.execute {
                try {
                    val reqConfig = MobileAds.getRequestConfiguration().toBuilder()
                        .setTestDeviceIds(listOf(AdRequest.DEVICE_ID_EMULATOR))
                        .build()
                    MobileAds.setRequestConfiguration(reqConfig)
                    MobileAds.initialize(context) {
                        isInitialized = true
                        isInitializing.set(false)
                        if (!isPremiumUser) {
                            mainHandler.postDelayed({
                                if (!isPremiumUser && !isRewardedAdValid()) preloadRewardedAd()
                                if (!isPremiumUser && !isAppOpenAdValid()) preloadAppOpenAd()
                                if (!isPremiumUser && !isInterstitialAdValid()) preloadInterstitialAd()
                            }, 1500L)
                        }
                    }
                } catch (e: Exception) {
                    isInitializing.set(false)
                    Log.e(TAG, "$LOG_PREFIX SDK_INITIALIZE_FAILED", e)
                }
            }
        }
    }

    private fun registerNetworkCallback() {
        try {
            val connectivityManager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val builder = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            connectivityManager?.registerNetworkCallback(builder.build(), object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    mainHandler.post {
                        if (!isPremiumUser && isInitialized) {
                            mainHandler.postDelayed({
                                if (!isPremiumUser && !isRewardedAdValid()) preloadRewardedAd()
                            }, 2000L)
                        }
                    }
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "$LOG_PREFIX Failed to register network callback", e)
        }
    }

    fun updatePremiumStatus(isPremium: Boolean) {
        this.isPremiumUser = isPremium
        if (isPremium) {
            destroyAllAds()
        } else if (!isInitialized) {
            initMobileAds()
        }
    }

    private fun buildAdRequest(): AdRequest = AdRequest.Builder().build()

    private fun getRetryDelay(attempt: Int): Long = when (attempt) {
        0 -> 2000L
        1 -> 5000L
        2 -> 10000L
        else -> 30000L
    }

    private fun updateRewardedUiState() {
        _rewardedAdState.value = when {
            isRewardedAdValid() || isRewardedInterstitialAdValid() -> RewardedAdState.AD_READY
            isRewardedLoading.get() || isRewardedInterstitialLoading.get() -> RewardedAdState.AD_LOADING
            else -> RewardedAdState.AD_NOT_AVAILABLE
        }
    }

    fun isRewardedAdValid(): Boolean {
        if (rewardedAd == null) return false
        val isValid = (System.currentTimeMillis() - rewardedAdLoadedTime) < AD_EXPIRATION_MS
        if (!isValid) {
            rewardedAd = null
            slotStates[AdSlotType.REWARDED] = AdState.NOT_AVAILABLE
            updateRewardedUiState()
        }
        return isValid
    }

    fun isRewardedInterstitialAdValid(): Boolean {
        if (rewardedInterstitialAd == null) return false
        val isValid = (System.currentTimeMillis() - rewardedInterstitialAdLoadedTime) < AD_EXPIRATION_MS
        if (!isValid) {
            rewardedInterstitialAd = null
            slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.NOT_AVAILABLE
            updateRewardedUiState()
        }
        return isValid
    }

    fun isInterstitialAdValid(): Boolean {
        if (interstitialAd == null) return false
        val isValid = (System.currentTimeMillis() - interstitialAdLoadedTime) < AD_EXPIRATION_MS
        if (!isValid) {
            interstitialAd = null
            slotStates[AdSlotType.INTERSTITIAL] = AdState.NOT_AVAILABLE
        }
        return isValid
    }

    fun isAppOpenAdValid(): Boolean {
        if (appOpenAd == null) return false
        val isValid = (System.currentTimeMillis() - appOpenAdLoadedTime) < FOUR_HOURS_MS
        if (!isValid) {
            appOpenAd = null
            slotStates[AdSlotType.APP_OPEN] = AdState.NOT_AVAILABLE
        }
        return isValid
    }

    fun preloadRewardedAd() {
        if (isPremiumUser) {
            _rewardedAdState.value = RewardedAdState.AD_NOT_AVAILABLE
            return
        }
        if (!isInitialized) initMobileAds()
        if (!isRewardedLoading.compareAndSet(false, true)) return
        if (isRewardedAdValid()) {
            isRewardedLoading.set(false)
            slotStates[AdSlotType.REWARDED] = AdState.READY
            updateRewardedUiState()
            return
        }

        rewardedAd = null
        slotStates[AdSlotType.REWARDED] = AdState.LOADING
        updateRewardedUiState()

        try {
            RewardedAd.load(
                context,
                REWARDED_AD_UNIT_ID,
                buildAdRequest(),
                object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) {
                        rewardedAd = ad
                        rewardedAdLoadedTime = System.currentTimeMillis()
                        isRewardedLoading.set(false)
                        rewardedRetryAttempt = 0
                        slotStates[AdSlotType.REWARDED] = AdState.READY
                        updateRewardedUiState()
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        rewardedAd = null
                        isRewardedLoading.set(false)
                        slotStates[AdSlotType.REWARDED] = AdState.FAILED
                        updateRewardedUiState()
                        val delay = getRetryDelay(rewardedRetryAttempt++)
                        logAdLoadFailure("Rewarded", loadAdError, delay)
                        rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        rewardedRetryRunnable = Runnable { preloadRewardedAd() }
                        mainHandler.postDelayed(rewardedRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            isRewardedLoading.set(false)
            slotStates[AdSlotType.REWARDED] = AdState.FAILED
            updateRewardedUiState()
        }
    }

    fun preloadRewardedInterstitialAd() {
        if (isPremiumUser) return
        if (!isInitialized) initMobileAds()
        if (!isRewardedInterstitialLoading.compareAndSet(false, true)) return
        if (isRewardedInterstitialAdValid()) {
            isRewardedInterstitialLoading.set(false)
            slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.READY
            updateRewardedUiState()
            return
        }

        rewardedInterstitialAd = null
        slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.LOADING
        updateRewardedUiState()

        try {
            RewardedInterstitialAd.load(
                context,
                REWARDED_INTERSTITIAL_AD_UNIT_ID,
                buildAdRequest(),
                object : RewardedInterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedInterstitialAd) {
                        rewardedInterstitialAd = ad
                        rewardedInterstitialAdLoadedTime = System.currentTimeMillis()
                        isRewardedInterstitialLoading.set(false)
                        rewardedInterstitialRetryAttempt = 0
                        slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.READY
                        updateRewardedUiState()
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        rewardedInterstitialAd = null
                        isRewardedInterstitialLoading.set(false)
                        slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.FAILED
                        updateRewardedUiState()
                        val delay = getRetryDelay(rewardedInterstitialRetryAttempt++)
                        logAdLoadFailure("RewardedInterstitial", loadAdError, delay)
                        rewardedInterstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        rewardedInterstitialRetryRunnable = Runnable { preloadRewardedInterstitialAd() }
                        mainHandler.postDelayed(rewardedInterstitialRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            isRewardedInterstitialLoading.set(false)
            slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.FAILED
            updateRewardedUiState()
        }
    }

    fun preloadSecondaryRewardedAd() {
        if (!isRewardedAdValid()) {
            preloadRewardedAd()
        } else if (!isRewardedInterstitialAdValid()) {
            preloadRewardedInterstitialAd()
        }
    }

    fun showRewardedAd(
        activity: Activity,
        onRewardEarned: () -> Unit,
        onAdNotReady: (() -> Unit)? = null,
        onAdDismissedWithoutReward: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onAdNotReady?.invoke()
            return
        }

        if (isRewardedAdValid()) {
            val ad = rewardedAd
            rewardedAd = null
            slotStates[AdSlotType.REWARDED] = AdState.SHOWING
            updateRewardedUiState()
            if (ad != null) {
                val rewardCallbackFired = AtomicBoolean(false)
                ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                    override fun onAdShowedFullScreenContent() {
                        isShowingFullScreenAd = true
                    }

                    override fun onAdDismissedFullScreenContent() {
                        isShowingFullScreenAd = false
                        slotStates[AdSlotType.REWARDED] = AdState.NOT_AVAILABLE
                        updateRewardedUiState()
                        if (!rewardCallbackFired.get()) onAdDismissedWithoutReward?.invoke()
                        mainHandler.postDelayed({ preloadRewardedAd() }, 1000L)
                    }

                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                        isShowingFullScreenAd = false
                        slotStates[AdSlotType.REWARDED] = AdState.FAILED
                        updateRewardedUiState()
                        preloadRewardedAd()
                        onAdNotReady?.invoke()
                    }
                }

                ad.show(activity) {
                    if (rewardCallbackFired.compareAndSet(false, true)) {
                        onRewardEarned()
                    }
                }
                return
            }
        }

        if (isRewardedInterstitialAdValid()) {
            showRewardedInterstitialAd(
                activity = activity,
                onRewardEarned = onRewardEarned,
                onAdNotReady = onAdNotReady,
                onAdDismissedWithoutReward = onAdDismissedWithoutReward
            )
            return
        }

        rewardedRetryAttempt = 0
        rewardedInterstitialRetryAttempt = 0
        preloadRewardedAd()
        preloadRewardedInterstitialAd()
        onAdNotReady?.invoke()
    }

    fun showRewardedInterstitialAd(
        activity: Activity,
        onRewardEarned: () -> Unit,
        onAdNotReady: (() -> Unit)? = null,
        onAdDismissedWithoutReward: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onAdNotReady?.invoke()
            return
        }

        val ad = rewardedInterstitialAd
        if (ad != null && isRewardedInterstitialAdValid()) {
            rewardedInterstitialAd = null
            slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.SHOWING
            updateRewardedUiState()

            val rewardCallbackFired = AtomicBoolean(false)
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    isShowingFullScreenAd = true
                }

                override fun onAdDismissedFullScreenContent() {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.NOT_AVAILABLE
                    updateRewardedUiState()
                    if (!rewardCallbackFired.get()) onAdDismissedWithoutReward?.invoke()
                    mainHandler.postDelayed({ preloadRewardedInterstitialAd() }, 1000L)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.FAILED
                    updateRewardedUiState()
                    preloadRewardedInterstitialAd()
                    onAdNotReady?.invoke()
                }
            }

            ad.show(activity) {
                if (rewardCallbackFired.compareAndSet(false, true)) {
                    onRewardEarned()
                }
            }
        } else {
            preloadRewardedInterstitialAd()
            onAdNotReady?.invoke()
        }
    }

    fun preloadInterstitialAd() {
        if (isPremiumUser) return
        if (!isInitialized) initMobileAds()
        if (!isInterstitialLoading.compareAndSet(false, true)) return
        if (isInterstitialAdValid()) {
            isInterstitialLoading.set(false)
            slotStates[AdSlotType.INTERSTITIAL] = AdState.READY
            return
        }

        interstitialAd = null
        slotStates[AdSlotType.INTERSTITIAL] = AdState.LOADING

        try {
            InterstitialAd.load(
                context,
                INTERSTITIAL_AD_UNIT_ID,
                buildAdRequest(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        interstitialAd = ad
                        interstitialAdLoadedTime = System.currentTimeMillis()
                        isInterstitialLoading.set(false)
                        interstitialRetryAttempt = 0
                        slotStates[AdSlotType.INTERSTITIAL] = AdState.READY
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        interstitialAd = null
                        isInterstitialLoading.set(false)
                        slotStates[AdSlotType.INTERSTITIAL] = AdState.FAILED
                        val delay = getRetryDelay(interstitialRetryAttempt++)
                        logAdLoadFailure("Interstitial", loadAdError, delay)
                        interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        interstitialRetryRunnable = Runnable { preloadInterstitialAd() }
                        mainHandler.postDelayed(interstitialRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            isInterstitialLoading.set(false)
            slotStates[AdSlotType.INTERSTITIAL] = AdState.FAILED
        }
    }

    fun onSocialTransition(activity: Activity?) {
        if (isPremiumUser || activity == null) return
        interactionCount++
        if (interactionCount == 3 && !isInterstitialAdValid() && !isInterstitialLoading.get()) {
            preloadInterstitialAd()
        }
        if (interactionCount >= 6) {
            interactionCount = 0
            showInterstitialAd(activity)
        }
    }

    fun showInterstitialAd(activity: Activity) {
        if (isPremiumUser || isShowingFullScreenAd) return
        if (activity.isFinishing || activity.isDestroyed) return

        val currentTime = System.currentTimeMillis()
        if (currentTime - lastInterstitialShowTime < INTERSTITIAL_COOLDOWN_MS) return

        val ad = interstitialAd
        if (ad != null && isInterstitialAdValid()) {
            interstitialAd = null
            slotStates[AdSlotType.INTERSTITIAL] = AdState.SHOWING
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    isShowingFullScreenAd = true
                    lastInterstitialShowTime = System.currentTimeMillis()
                }

                override fun onAdDismissedFullScreenContent() {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.INTERSTITIAL] = AdState.NOT_AVAILABLE
                    mainHandler.postDelayed({ preloadInterstitialAd() }, 1000L)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.INTERSTITIAL] = AdState.FAILED
                    preloadInterstitialAd()
                }
            }
            ad.show(activity)
        } else {
            preloadInterstitialAd()
        }
    }

    fun preloadAppOpenAd() {
        if (isPremiumUser) return
        if (!isInitialized) initMobileAds()
        if (!isAppOpenLoading.compareAndSet(false, true)) return
        if (isAppOpenAdValid()) {
            isAppOpenLoading.set(false)
            slotStates[AdSlotType.APP_OPEN] = AdState.READY
            return
        }

        appOpenAd = null
        slotStates[AdSlotType.APP_OPEN] = AdState.LOADING

        try {
            AppOpenAd.load(
                context,
                APP_OPEN_AD_UNIT_ID,
                buildAdRequest(),
                object : AppOpenAd.AppOpenAdLoadCallback() {
                    override fun onAdLoaded(ad: AppOpenAd) {
                        appOpenAd = ad
                        appOpenAdLoadedTime = System.currentTimeMillis()
                        isAppOpenLoading.set(false)
                        appOpenRetryAttempt = 0
                        slotStates[AdSlotType.APP_OPEN] = AdState.READY
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        appOpenAd = null
                        isAppOpenLoading.set(false)
                        slotStates[AdSlotType.APP_OPEN] = AdState.FAILED
                        val delay = getRetryDelay(appOpenRetryAttempt++)
                        logAdLoadFailure("AppOpen", loadAdError, delay)
                        appOpenRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        appOpenRetryRunnable = Runnable { preloadAppOpenAd() }
                        mainHandler.postDelayed(appOpenRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            isAppOpenLoading.set(false)
            slotStates[AdSlotType.APP_OPEN] = AdState.FAILED
        }
    }

    fun showAppOpenAdIfAvailable(activity: Activity, isAuthOrOnboarding: Boolean = false) {
        if (isPremiumUser || isAuthOrOnboarding || isShowingFullScreenAd) return
        if (activity.isFinishing || activity.isDestroyed) return

        val lastShownTime = sharedPrefs.getLong(KEY_LAST_APP_OPEN_AD_TIME, 0L)
        if (System.currentTimeMillis() - lastShownTime < FOUR_HOURS_MS) return

        val ad = appOpenAd
        if (ad != null && isAppOpenAdValid()) {
            appOpenAd = null
            slotStates[AdSlotType.APP_OPEN] = AdState.SHOWING
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    isShowingFullScreenAd = true
                }

                override fun onAdDismissedFullScreenContent() {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.APP_OPEN] = AdState.NOT_AVAILABLE
                    sharedPrefs.edit().putLong(KEY_LAST_APP_OPEN_AD_TIME, System.currentTimeMillis()).apply()
                    mainHandler.postDelayed({ preloadAppOpenAd() }, 1000L)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.APP_OPEN] = AdState.FAILED
                    preloadAppOpenAd()
                }
            }
            ad.show(activity)
        } else {
            preloadAppOpenAd()
        }
    }

    fun loadNativeAd(onAdLoaded: (NativeAd) -> Unit, onAdFailed: () -> Unit) {
        if (isPremiumUser) {
            onAdFailed()
            return
        }
        try {
            val builder = AdLoader.Builder(context, NATIVE_AD_UNIT_ID)
                .forNativeAd { nativeAd -> onAdLoaded(nativeAd) }
                .withAdListener(object : com.google.android.gms.ads.AdListener() {
                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        logAdLoadFailure("Native", loadAdError)
                        onAdFailed()
                    }
                })
                .withNativeAdOptions(
                    NativeAdOptions.Builder()
                        .setReturnUrlsForImageAssets(false)
                        .setRequestMultipleImages(false)
                        .setMediaAspectRatio(NativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_LANDSCAPE)
                        .setVideoOptions(
                            VideoOptions.Builder()
                                .setStartMuted(true)
                                .setClickToExpandRequested(true)
                                .build()
                        )
                        .build()
                )
            builder.build().loadAd(buildAdRequest())
        } catch (e: Exception) {
            onAdFailed()
        }
    }

    fun destroyAllAds() {
        try {
            rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
            rewardedInterstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
            interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
            appOpenRetryRunnable?.let { mainHandler.removeCallbacks(it) }
            appOpenAd = null
            interstitialAd = null
            rewardedAd = null
            rewardedInterstitialAd = null
            AdSlotType.entries.forEach { slotStates[it] = AdState.NOT_AVAILABLE }
            _rewardedAdState.value = RewardedAdState.AD_NOT_AVAILABLE
        } catch (_: Exception) {}
    }
}
