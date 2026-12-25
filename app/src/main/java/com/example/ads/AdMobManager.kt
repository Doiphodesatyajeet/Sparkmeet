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
import com.google.android.gms.ads.OnUserEarnedRewardListener
import com.google.android.gms.ads.VideoOptions
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions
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

enum class AdEntitlementStatus {
    UNRESOLVED,
    FREE,
    PREMIUM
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
    @Volatile
    private var entitlementStatus: AdEntitlementStatus = AdEntitlementStatus.UNRESOLVED
    @Volatile
    private var isPremiumUser = false
    @Volatile
    private var entitlementGeneration = 0L

    private val _entitlementStatusFlow = MutableStateFlow(AdEntitlementStatus.UNRESOLVED)
    val entitlementStatusFlow: StateFlow<AdEntitlementStatus> = _entitlementStatusFlow.asStateFlow()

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

    internal var testRewardedAdLauncher: ((
        rewardEarnedListener: OnUserEarnedRewardListener,
        onAdClosed: () -> Unit,
        onAdFailedToShow: () -> Unit
    ) -> Unit)? = null

    /**
     * Builds the official AdMob [OnUserEarnedRewardListener] guarded by a per-ad [AtomicBoolean]
     * so duplicate SDK callbacks cannot credit multiple rewards for the same ad impression.
     *
     * Security Notice: Client-side [OnUserEarnedRewardListener] callbacks are NOT tamper-proof
     * and must NOT be treated as secure server-verified entitlements.
     */
    internal fun buildRewardEarnedListener(
        rewardCallbackFired: AtomicBoolean,
        onRewardEarned: () -> Unit
    ): OnUserEarnedRewardListener = OnUserEarnedRewardListener { _ ->
        if (rewardCallbackFired.compareAndSet(false, true)) {
            onRewardEarned()
        }
    }

    init {
        registerNetworkCallback()
    }

    fun isAdLoadingAllowed(): Boolean = entitlementStatus == AdEntitlementStatus.FREE

    fun currentEntitlementStatus(): AdEntitlementStatus = entitlementStatus

    internal fun slotStateForTesting(slot: AdSlotType): AdState = slotStates[slot] ?: AdState.NOT_AVAILABLE

    internal fun isSdkInitializedForTesting(): Boolean = isInitialized

    fun initialize() {
        if (!isAdLoadingAllowed()) return
        initMobileAds()
    }

    @Synchronized
    private fun initMobileAds() {
        if (isInitialized || !isAdLoadingAllowed()) return
        val initGen = entitlementGeneration
        if (isInitializing.compareAndSet(false, true)) {
            initExecutor.execute {
                try {
                    if (initGen != entitlementGeneration || !isAdLoadingAllowed()) {
                        isInitializing.set(false)
                        return@execute
                    }
                    val reqConfig = MobileAds.getRequestConfiguration().toBuilder()
                        .setTestDeviceIds(listOf(AdRequest.DEVICE_ID_EMULATOR))
                        .build()
                    MobileAds.setRequestConfiguration(reqConfig)
                    MobileAds.initialize(context) {
                        isInitialized = true
                        isInitializing.set(false)
                        if (initGen == entitlementGeneration && isAdLoadingAllowed()) {
                            mainHandler.post {
                                if (initGen == entitlementGeneration && isAdLoadingAllowed()) {
                                    if (!isRewardedAdValid()) preloadRewardedAd()
                                    if (!isAppOpenAdValid()) preloadAppOpenAd()
                                    if (!isInterstitialAdValid()) preloadInterstitialAd()
                                }
                            }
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
                    val netGen = entitlementGeneration
                    mainHandler.post {
                        if (netGen == entitlementGeneration && isAdLoadingAllowed() && isInitialized && !isRewardedAdValid()) {
                            preloadRewardedAd()
                        }
                    }
                }
            })
        } catch (e: Exception) {
            Log.e(TAG, "$LOG_PREFIX Failed to register network callback", e)
        }
    }

    fun isPremiumAdFree(): Boolean = isPremiumUser

    fun updateEntitlementStatus(status: AdEntitlementStatus) {
        val statusChanged: Boolean
        synchronized(this) {
            statusChanged = this.entitlementStatus != status
            if (statusChanged) {
                entitlementGeneration += 1L
                this.entitlementStatus = status
                this.isPremiumUser = (status == AdEntitlementStatus.PREMIUM)
                _entitlementStatusFlow.value = status
            }
        }
        when (status) {
            AdEntitlementStatus.PREMIUM,
            AdEntitlementStatus.UNRESOLVED -> {
                destroyAllAds()
            }
            AdEntitlementStatus.FREE -> {
                if (!isInitialized) {
                    initMobileAds()
                } else if (statusChanged) {
                    preloadSecondaryRewardedAd()
                }
            }
        }
    }

    @Deprecated("Use updateEntitlementStatus with explicitly verified AdEntitlementStatus")
    fun updatePremiumStatus(isPremium: Boolean) {
        updateEntitlementStatus(if (isPremium) AdEntitlementStatus.PREMIUM else AdEntitlementStatus.FREE)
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
        if (!isAdLoadingAllowed()) {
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

        val loadGen = entitlementGeneration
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
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isRewardedLoading.set(false)
                            return
                        }
                        rewardedAd = ad
                        rewardedAdLoadedTime = System.currentTimeMillis()
                        isRewardedLoading.set(false)
                        rewardedRetryAttempt = 0
                        slotStates[AdSlotType.REWARDED] = AdState.READY
                        updateRewardedUiState()
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isRewardedLoading.set(false)
                            return
                        }
                        rewardedAd = null
                        isRewardedLoading.set(false)
                        slotStates[AdSlotType.REWARDED] = AdState.FAILED
                        updateRewardedUiState()
                        val delay = getRetryDelay(rewardedRetryAttempt++)
                        logAdLoadFailure("Rewarded", loadAdError, delay)
                        rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        rewardedRetryRunnable = Runnable {
                            if (loadGen == entitlementGeneration && isAdLoadingAllowed()) {
                                preloadRewardedAd()
                            }
                        }
                        mainHandler.postDelayed(rewardedRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            if (loadGen == entitlementGeneration) {
                isRewardedLoading.set(false)
                slotStates[AdSlotType.REWARDED] = AdState.FAILED
                updateRewardedUiState()
            }
        }
    }

    fun preloadRewardedInterstitialAd() {
        if (!isAdLoadingAllowed()) return
        if (!isInitialized) initMobileAds()
        if (!isRewardedInterstitialLoading.compareAndSet(false, true)) return
        if (isRewardedInterstitialAdValid()) {
            isRewardedInterstitialLoading.set(false)
            slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.READY
            updateRewardedUiState()
            return
        }

        val loadGen = entitlementGeneration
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
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isRewardedInterstitialLoading.set(false)
                            return
                        }
                        rewardedInterstitialAd = ad
                        rewardedInterstitialAdLoadedTime = System.currentTimeMillis()
                        isRewardedInterstitialLoading.set(false)
                        rewardedInterstitialRetryAttempt = 0
                        slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.READY
                        updateRewardedUiState()
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isRewardedInterstitialLoading.set(false)
                            return
                        }
                        rewardedInterstitialAd = null
                        isRewardedInterstitialLoading.set(false)
                        slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.FAILED
                        updateRewardedUiState()
                        val delay = getRetryDelay(rewardedInterstitialRetryAttempt++)
                        logAdLoadFailure("RewardedInterstitial", loadAdError, delay)
                        rewardedInterstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        rewardedInterstitialRetryRunnable = Runnable {
                            if (loadGen == entitlementGeneration && isAdLoadingAllowed()) {
                                preloadRewardedInterstitialAd()
                            }
                        }
                        mainHandler.postDelayed(rewardedInterstitialRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            if (loadGen == entitlementGeneration) {
                isRewardedInterstitialLoading.set(false)
                slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.FAILED
                updateRewardedUiState()
            }
        }
    }

    fun preloadSecondaryRewardedAd() {
        if (!isAdLoadingAllowed()) return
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
        onAdDismissedWithoutReward: (() -> Unit)? = null,
        ssvUserId: String? = null,
        ssvCustomData: String? = null
    ) {
        if (!isAdLoadingAllowed()) {
            destroyAllAds()
            onAdNotReady?.invoke()
            return
        }
        if (activity.isFinishing || activity.isDestroyed || isShowingFullScreenAd) {
            onAdNotReady?.invoke()
            return
        }

        val testLauncher = testRewardedAdLauncher
        if (testLauncher != null) {
            val rewardCallbackFired = AtomicBoolean(false)
            val rewardEarnedListener = buildRewardEarnedListener(rewardCallbackFired, onRewardEarned)
            isShowingFullScreenAd = true
            testLauncher(
                rewardEarnedListener,
                {
                    isShowingFullScreenAd = false
                    if (!rewardCallbackFired.get()) onAdDismissedWithoutReward?.invoke()
                },
                {
                    isShowingFullScreenAd = false
                    onAdNotReady?.invoke()
                }
            )
            return
        }

        val showGen = entitlementGeneration
        if (isRewardedAdValid()) {
            val ad = rewardedAd
            rewardedAd = null
            slotStates[AdSlotType.REWARDED] = AdState.SHOWING
            updateRewardedUiState()
            if (ad != null) {
                val ssvOptions = buildSsvOptions(ssvUserId, ssvCustomData)
                if (ssvOptions != null) {
                    ad.setServerSideVerificationOptions(ssvOptions)
                }
                val rewardCallbackFired = AtomicBoolean(false)
                val rewardEarnedListener = buildRewardEarnedListener(rewardCallbackFired, onRewardEarned)
                ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                    override fun onAdShowedFullScreenContent() {
                        isShowingFullScreenAd = true
                    }

                    override fun onAdDismissedFullScreenContent() {
                        isShowingFullScreenAd = false
                        slotStates[AdSlotType.REWARDED] = AdState.NOT_AVAILABLE
                        updateRewardedUiState()
                        // Never grant rewards simply because the ad closed without OnUserEarnedRewardListener firing.
                        if (!rewardCallbackFired.get()) onAdDismissedWithoutReward?.invoke()
                        mainHandler.postDelayed({
                            if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                                preloadRewardedAd()
                            }
                        }, 1000L)
                    }

                    override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                        isShowingFullScreenAd = false
                        slotStates[AdSlotType.REWARDED] = AdState.FAILED
                        updateRewardedUiState()
                        if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                            preloadRewardedAd()
                        }
                        onAdNotReady?.invoke()
                    }
                }

                try {
                    ad.show(activity, rewardEarnedListener)
                } catch (e: Exception) {
                    Log.w(TAG, "$LOG_PREFIX Failed to show RewardedAd: ${e.message}")
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.REWARDED] = AdState.FAILED
                    updateRewardedUiState()
                    if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                        preloadRewardedAd()
                    }
                    onAdNotReady?.invoke()
                }
                return
            }
        }

        if (isRewardedInterstitialAdValid()) {
            showRewardedInterstitialAd(
                activity = activity,
                onRewardEarned = onRewardEarned,
                onAdNotReady = onAdNotReady,
                onAdDismissedWithoutReward = onAdDismissedWithoutReward,
                ssvUserId = ssvUserId,
                ssvCustomData = ssvCustomData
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
        onAdDismissedWithoutReward: (() -> Unit)? = null,
        ssvUserId: String? = null,
        ssvCustomData: String? = null
    ) {
        if (!isAdLoadingAllowed()) {
            destroyAllAds()
            onAdNotReady?.invoke()
            return
        }
        if (activity.isFinishing || activity.isDestroyed || isShowingFullScreenAd) {
            onAdNotReady?.invoke()
            return
        }

        val showGen = entitlementGeneration
        val ad = rewardedInterstitialAd
        if (ad != null && isRewardedInterstitialAdValid()) {
            rewardedInterstitialAd = null
            slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.SHOWING
            updateRewardedUiState()

            val ssvOptions = buildSsvOptions(ssvUserId, ssvCustomData)
            if (ssvOptions != null) {
                ad.setServerSideVerificationOptions(ssvOptions)
            }

            val rewardCallbackFired = AtomicBoolean(false)
            val rewardEarnedListener = buildRewardEarnedListener(rewardCallbackFired, onRewardEarned)
            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    isShowingFullScreenAd = true
                }

                override fun onAdDismissedFullScreenContent() {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.NOT_AVAILABLE
                    updateRewardedUiState()
                    // Never grant rewards simply because the ad closed without OnUserEarnedRewardListener firing.
                    if (!rewardCallbackFired.get()) onAdDismissedWithoutReward?.invoke()
                    mainHandler.postDelayed({
                        if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                            preloadRewardedInterstitialAd()
                        }
                    }, 1000L)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.FAILED
                    updateRewardedUiState()
                    if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                        preloadRewardedInterstitialAd()
                    }
                    onAdNotReady?.invoke()
                }
            }

            try {
                ad.show(activity, rewardEarnedListener)
            } catch (e: Exception) {
                Log.w(TAG, "$LOG_PREFIX Failed to show RewardedInterstitialAd: ${e.message}")
                isShowingFullScreenAd = false
                slotStates[AdSlotType.REWARDED_INTERSTITIAL] = AdState.FAILED
                updateRewardedUiState()
                if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                    preloadRewardedInterstitialAd()
                }
                onAdNotReady?.invoke()
            }
        } else {
            preloadRewardedInterstitialAd()
            onAdNotReady?.invoke()
        }
    }

    private fun buildSsvOptions(
        ssvUserId: String?,
        ssvCustomData: String?
    ): ServerSideVerificationOptions? {
        val cleanUser = ssvUserId?.trim().orEmpty()
        val cleanData = ssvCustomData?.trim().orEmpty()
        if (cleanUser.isEmpty() && cleanData.isEmpty()) return null
        return ServerSideVerificationOptions.Builder().apply {
            if (cleanUser.isNotEmpty()) setUserId(cleanUser)
            if (cleanData.isNotEmpty()) setCustomData(cleanData)
        }.build()
    }

    fun preloadInterstitialAd() {
        if (!isAdLoadingAllowed()) return
        if (!isInitialized) initMobileAds()
        if (!isInterstitialLoading.compareAndSet(false, true)) return
        if (isInterstitialAdValid()) {
            isInterstitialLoading.set(false)
            slotStates[AdSlotType.INTERSTITIAL] = AdState.READY
            return
        }

        val loadGen = entitlementGeneration
        interstitialAd = null
        slotStates[AdSlotType.INTERSTITIAL] = AdState.LOADING

        try {
            InterstitialAd.load(
                context,
                INTERSTITIAL_AD_UNIT_ID,
                buildAdRequest(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isInterstitialLoading.set(false)
                            return
                        }
                        interstitialAd = ad
                        interstitialAdLoadedTime = System.currentTimeMillis()
                        isInterstitialLoading.set(false)
                        interstitialRetryAttempt = 0
                        slotStates[AdSlotType.INTERSTITIAL] = AdState.READY
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isInterstitialLoading.set(false)
                            return
                        }
                        interstitialAd = null
                        isInterstitialLoading.set(false)
                        slotStates[AdSlotType.INTERSTITIAL] = AdState.FAILED
                        val delay = getRetryDelay(interstitialRetryAttempt++)
                        logAdLoadFailure("Interstitial", loadAdError, delay)
                        interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        interstitialRetryRunnable = Runnable {
                            if (loadGen == entitlementGeneration && isAdLoadingAllowed()) {
                                preloadInterstitialAd()
                            }
                        }
                        mainHandler.postDelayed(interstitialRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            if (loadGen == entitlementGeneration) {
                isInterstitialLoading.set(false)
                slotStates[AdSlotType.INTERSTITIAL] = AdState.FAILED
            }
        }
    }

    fun onSocialTransition(activity: Activity?) {
        if (!isAdLoadingAllowed() || activity == null) return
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
        if (!isAdLoadingAllowed()) {
            destroyAllAds()
            return
        }
        if (isShowingFullScreenAd || activity.isFinishing || activity.isDestroyed) return

        val currentTime = System.currentTimeMillis()
        if (currentTime - lastInterstitialShowTime < INTERSTITIAL_COOLDOWN_MS) return

        val showGen = entitlementGeneration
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
                    mainHandler.postDelayed({
                        if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                            preloadInterstitialAd()
                        }
                    }, 1000L)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.INTERSTITIAL] = AdState.FAILED
                    if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                        preloadInterstitialAd()
                    }
                }
            }
            ad.show(activity)
        } else {
            preloadInterstitialAd()
        }
    }

    fun preloadAppOpenAd() {
        if (!isAdLoadingAllowed()) return
        if (!isInitialized) initMobileAds()
        if (!isAppOpenLoading.compareAndSet(false, true)) return
        if (isAppOpenAdValid()) {
            isAppOpenLoading.set(false)
            slotStates[AdSlotType.APP_OPEN] = AdState.READY
            return
        }

        val loadGen = entitlementGeneration
        appOpenAd = null
        slotStates[AdSlotType.APP_OPEN] = AdState.LOADING

        try {
            AppOpenAd.load(
                context,
                APP_OPEN_AD_UNIT_ID,
                buildAdRequest(),
                object : AppOpenAd.AppOpenAdLoadCallback() {
                    override fun onAdLoaded(ad: AppOpenAd) {
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isAppOpenLoading.set(false)
                            return
                        }
                        appOpenAd = ad
                        appOpenAdLoadedTime = System.currentTimeMillis()
                        isAppOpenLoading.set(false)
                        appOpenRetryAttempt = 0
                        slotStates[AdSlotType.APP_OPEN] = AdState.READY
                    }

                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            isAppOpenLoading.set(false)
                            return
                        }
                        appOpenAd = null
                        isAppOpenLoading.set(false)
                        slotStates[AdSlotType.APP_OPEN] = AdState.FAILED
                        val delay = getRetryDelay(appOpenRetryAttempt++)
                        logAdLoadFailure("AppOpen", loadAdError, delay)
                        appOpenRetryRunnable?.let { mainHandler.removeCallbacks(it) }
                        appOpenRetryRunnable = Runnable {
                            if (loadGen == entitlementGeneration && isAdLoadingAllowed()) {
                                preloadAppOpenAd()
                            }
                        }
                        mainHandler.postDelayed(appOpenRetryRunnable!!, delay)
                    }
                }
            )
        } catch (e: Exception) {
            if (loadGen == entitlementGeneration) {
                isAppOpenLoading.set(false)
                slotStates[AdSlotType.APP_OPEN] = AdState.FAILED
            }
        }
    }

    fun showAppOpenAdIfAvailable(activity: Activity, isAuthOrOnboarding: Boolean = false) {
        if (!isAdLoadingAllowed()) {
            destroyAllAds()
            return
        }
        if (isAuthOrOnboarding || isShowingFullScreenAd) return
        if (activity.isFinishing || activity.isDestroyed) return

        val lastShownTime = sharedPrefs.getLong(KEY_LAST_APP_OPEN_AD_TIME, 0L)
        if (System.currentTimeMillis() - lastShownTime < FOUR_HOURS_MS) return

        val showGen = entitlementGeneration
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
                    mainHandler.postDelayed({
                        if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                            preloadAppOpenAd()
                        }
                    }, 1000L)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    isShowingFullScreenAd = false
                    slotStates[AdSlotType.APP_OPEN] = AdState.FAILED
                    if (showGen == entitlementGeneration && isAdLoadingAllowed()) {
                        preloadAppOpenAd()
                    }
                }
            }
            ad.show(activity)
        } else {
            preloadAppOpenAd()
        }
    }

    fun loadNativeAd(onAdLoaded: (NativeAd) -> Unit, onAdFailed: () -> Unit) {
        if (!isAdLoadingAllowed()) {
            onAdFailed()
            return
        }
        if (!isInitialized) initMobileAds()
        val loadGen = entitlementGeneration
        try {
            val builder = AdLoader.Builder(context, NATIVE_AD_UNIT_ID)
                .forNativeAd { nativeAd ->
                    if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                        try {
                            nativeAd.destroy()
                        } catch (_: Exception) {}
                        onAdFailed()
                        return@forNativeAd
                    }
                    onAdLoaded(nativeAd)
                }
                .withAdListener(object : com.google.android.gms.ads.AdListener() {
                    override fun onAdFailedToLoad(loadAdError: LoadAdError) {
                        if (loadGen != entitlementGeneration || !isAdLoadingAllowed()) {
                            onAdFailed()
                            return
                        }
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
            mainHandler.removeCallbacksAndMessages(null)
            rewardedRetryRunnable = null
            rewardedInterstitialRetryRunnable = null
            interstitialRetryRunnable = null
            appOpenRetryRunnable = null
            isRewardedLoading.set(false)
            isRewardedInterstitialLoading.set(false)
            isInterstitialLoading.set(false)
            isAppOpenLoading.set(false)
            interactionCount = 0
            appOpenAd = null
            interstitialAd = null
            rewardedAd = null
            rewardedInterstitialAd = null
            AdSlotType.entries.forEach { slotStates[it] = AdState.NOT_AVAILABLE }
            _rewardedAdState.value = RewardedAdState.AD_NOT_AVAILABLE
        } catch (_: Exception) {}
    }
}
