package com.example.data.repository

import android.util.Log
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import java.util.UUID

class SafetyRepository(
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance()
) {
    companion object {
        private const val TAG = "SafetyRepository"
    }

    suspend fun submitReport(
        reporterId: String,
        reportedUserId: String,
        reportedPostId: String = "",
        reason: String,
        details: String = ""
    ): Result<Unit> {
        if (reporterId.isBlank() || reportedUserId.isBlank()) {
            return Result.failure(IllegalArgumentException("Invalid report target"))
        }
        return try {
            val reportId = "rep_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
            val targetType = if (reportedPostId.isNotBlank()) "POST" else "USER"
            firestore.collection("reports")
                .document(reportId)
                .set(
                    mapOf(
                        "reportId" to reportId,
                        "reporterId" to reporterId,
                        "reportedUserId" to reportedUserId,
                        "reportedPostId" to reportedPostId,
                        "targetType" to targetType,
                        "reason" to reason.trim(),
                        "details" to details.trim(),
                        "createdAt" to System.currentTimeMillis(),
                        "isResolved" to false
                    )
                )
                .await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "submitReport failed", e)
            Result.failure(e)
        }
    }
}
