package com.example.service

object SparkActiveSessionManager {
    @Volatile
    var activeChatUserId: String? = null

    @Volatile
    var isAppInForeground: Boolean = false
}
