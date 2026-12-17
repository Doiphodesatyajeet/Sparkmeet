package com.example.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R

object SparkNotificationHelper {

    const val CHANNEL_CHAT = "spark_chat_channel"
    const val CHANNEL_SOCIAL = "spark_social_channel"
    const val CHANNEL_UPDATES = "spark_updates_channel"

    fun createNotificationChannels(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val audioAttributes = AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .build()

            val chatChannel = NotificationChannel(
                CHANNEL_CHAT,
                "Messages",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for direct messages from friends"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 200, 150, 200)
                setSound(soundUri, audioAttributes)
                setShowBadge(true)
                lockscreenVisibility = android.app.Notification.VISIBILITY_PRIVATE
            }

            val socialChannel = NotificationChannel(
                CHANNEL_SOCIAL,
                "Friend Requests & Activity",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notifications for friend requests, accepted connections, likes, and comments"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 200, 150, 200)
                setSound(soundUri, audioAttributes)
                setShowBadge(true)
            }

            val updatesChannel = NotificationChannel(
                CHANNEL_UPDATES,
                "App Updates",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Notifications for Matang Connect updates"
                setShowBadge(true)
            }

            notificationManager.createNotificationChannels(
                listOf(chatChannel, socialChannel, updatesChannel)
            )
        }
    }

    fun showNotification(
        context: Context,
        title: String,
        body: String,
        type: String = "CHAT",
        targetUid: String = "",
        conversationId: String = ""
    ) {
        val notificationManager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        createNotificationChannels(context)

        val normalizedType = type.uppercase()
        val channelId = when (normalizedType) {
            "FRIEND_REQUEST", "REQUEST_ACCEPTED", "POST_LIKE", "POST_COMMENT" -> CHANNEL_SOCIAL
            "UPDATE" -> CHANNEL_UPDATES
            else -> CHANNEL_CHAT
        }

        val targetScreen = when (normalizedType) {
            "FRIEND_REQUEST", "REQUEST_ACCEPTED" -> "connections"
            "POST_LIKE", "POST_COMMENT" -> "notifications"
            else -> "chat"
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            action = if (targetScreen == "chat") "OPEN_CHAT_ACTIVITY" else "OPEN_MAIN_ACTIVITY"
            putExtra("extra_target_screen", targetScreen)
            putExtra("extra_target_uid", targetUid)
            putExtra("senderId", targetUid)
            putExtra("conversationId", conversationId)
            putExtra("type", type)
        }

        val stableKey = when {
            targetScreen == "chat" && conversationId.isNotBlank() -> "chat_$conversationId"
            targetScreen == "chat" && targetUid.isNotBlank() -> "chat_$targetUid"
            targetUid.isNotBlank() -> "social_${normalizedType}_$targetUid"
            else -> "general_$normalizedType"
        }
        val notificationId = stableNotificationIdForKey(stableKey)

        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val publicVersion = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_matang_connect_notification)
            .setColor(0xFF5D20C3.toInt())
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(if (targetScreen == "chat") "New message" else "New notification")
            .build()

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_matang_connect_notification)
            .setColor(0xFF5D20C3.toInt())
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setSound(soundUri)
            .setContentIntent(pendingIntent)

        notificationManager.notify(notificationId, builder.build())
    }

    internal fun stableNotificationIdForKey(key: String): Int {
        val positiveHash = key.hashCode() and 0x7FFFFFFF
        return if (positiveHash == 0) 1001 else positiveHash
    }
}
