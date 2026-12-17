package com.example.update

import android.app.Activity
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class InAppUpdateManager(private val activity: ComponentActivity) {

    private val appUpdateManager: AppUpdateManager = AppUpdateManagerFactory.create(activity)

    private val _isUpdateDownloaded = MutableStateFlow(false)
    val isUpdateDownloaded: StateFlow<Boolean> = _isUpdateDownloaded.asStateFlow()

    private val _isUpdateInProgress = MutableStateFlow(false)
    val isUpdateInProgress: StateFlow<Boolean> = _isUpdateInProgress.asStateFlow()

    private val updateActivityResultLauncher: ActivityResultLauncher<IntentSenderRequest> =
        activity.registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode != Activity.RESULT_OK) {
                Log.d(TAG, "In-app update flow canceled or failed with resultCode: ${result.resultCode}")
            } else {
                Log.d(TAG, "In-app update flow started successfully.")
            }
        }

    private val installStateUpdatedListener = InstallStateUpdatedListener { state ->
        when (state.installStatus()) {
            InstallStatus.DOWNLOADING -> {
                _isUpdateInProgress.value = true
                Log.d(TAG, "In-app update is downloading...")
            }
            InstallStatus.DOWNLOADED -> {
                _isUpdateInProgress.value = false
                _isUpdateDownloaded.value = true
                Log.d(TAG, "In-app update downloaded successfully.")
            }
            InstallStatus.FAILED, InstallStatus.CANCELED -> {
                _isUpdateInProgress.value = false
                Log.d(TAG, "In-app update status failed or canceled: ${state.installErrorCode()}")
            }
            else -> {
                Log.d(TAG, "In-app update status: ${state.installStatus()}")
            }
        }
    }

    init {
        appUpdateManager.registerListener(installStateUpdatedListener)
    }

    /**
     * Checks if a newer version is available on Google Play.
     * If available, triggers the flexible update dialog.
     */
    fun checkForAppUpdate() {
        appUpdateManager.appUpdateInfo.addOnSuccessListener { appUpdateInfo ->
            if (appUpdateInfo.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                && appUpdateInfo.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE)
            ) {
                try {
                    appUpdateManager.startUpdateFlowForResult(
                        appUpdateInfo,
                        updateActivityResultLauncher,
                        AppUpdateOptions.defaultOptions(AppUpdateType.FLEXIBLE)
                    )
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to start in-app update flow", e)
                }
            } else if (appUpdateInfo.installStatus() == InstallStatus.DOWNLOADED) {
                _isUpdateDownloaded.value = true
            }
        }.addOnFailureListener { e ->
            Log.w(TAG, "In-app update check unavailable on this device/environment: ${e.message}")
        }
    }

    /**
     * Resume check on activity onResume to see if update completed download.
     */
    fun onResume() {
        appUpdateManager.appUpdateInfo.addOnSuccessListener { appUpdateInfo ->
            if (appUpdateInfo.installStatus() == InstallStatus.DOWNLOADED) {
                _isUpdateDownloaded.value = true
            }
        }
    }

    /**
     * Completes the flexible update flow by restarting the app.
     */
    fun completeUpdate() {
        if (_isUpdateDownloaded.value) {
            appUpdateManager.completeUpdate()
        }
    }

    /**
     * Unregisters the install state listener.
     */
    fun unregisterListener() {
        try {
            appUpdateManager.unregisterListener(installStateUpdatedListener)
        } catch (e: Exception) {
            Log.e(TAG, "Error unregistering install listener", e)
        }
    }

    companion object {
        private const val TAG = "InAppUpdateManager"
    }
}
