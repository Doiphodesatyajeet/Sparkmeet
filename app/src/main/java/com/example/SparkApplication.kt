package com.example

import android.app.Application
import android.util.Log
import com.example.ads.AdMobManager
import com.example.service.SparkNotificationHelper
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging

class SparkApplication : Application() {

    companion object {
        private const val TAG = "SparkApplication"
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "[SPARK][APP] Application onCreate - Initializing notification channels, Firebase & AdMob")

        // 1. Initialize Notification Channels early for all Android O+ devices
        try {
            SparkNotificationHelper.createNotificationChannels(this)
            Log.i(TAG, "[SPARK][NOTIF] Notification channels initialized successfully")
        } catch (e: Exception) {
            Log.e(TAG, "[SPARK][NOTIF] Failed to initialize notification channels", e)
        }

        // 2. Ensure FirebaseApp is correctly initialized
        try {
            if (FirebaseApp.getApps(this).isEmpty()) {
                val options = FirebaseOptions.fromResource(this)
                if (options != null) {
                    FirebaseApp.initializeApp(this, options)
                    Log.i(TAG, "[SPARK][FIREBASE] FirebaseApp initialized from resources")
                } else {
                    FirebaseApp.initializeApp(this)
                    Log.i(TAG, "[SPARK][FIREBASE] FirebaseApp initialized with default provider")
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "[SPARK][FIREBASE] FirebaseApp initialization warning: ${e.message}")
        }

        // 3. Ensure FirebaseMessaging auto initialization is reliably enabled
        try {
            FirebaseMessaging.getInstance().isAutoInitEnabled = true
            Log.i(TAG, "[SPARK][FCM] FirebaseMessaging isAutoInitEnabled set to true")
        } catch (e: Exception) {
            Log.w(TAG, "[SPARK][FCM] Failed to set isAutoInitEnabled: ${e.message}")
        }

        // 4. Initialize AdMob asynchronously without blocking Application.onCreate() with WebView setup

        // 5. Early AdMob initialization
        try {
            AdMobManager.getInstance(this).initialize()
        } catch (e: Exception) {
            Log.e(TAG, "[SPARK][APP] Error during early AdMob initialization", e)
        }
    }
}
