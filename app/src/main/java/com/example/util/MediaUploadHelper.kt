package com.example.util

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.firebase.storage.FirebaseStorage
import kotlinx.coroutines.tasks.await
import java.util.UUID

object MediaUploadHelper {
    private const val TAG = "MediaUploadHelper"

    suspend fun uploadProfileOrPostImage(
        context: Context,
        imageUri: Uri,
        userId: String
    ): String? {
        val cloudinaryUrl = CloudinaryUploader.uploadImage(context, imageUri)
        if (!cloudinaryUrl.isNullOrBlank()) return cloudinaryUrl

        return try {
            val fileId = "${UUID.randomUUID()}.jpg"
            val ref = FirebaseStorage.getInstance()
                .reference
                .child("users/$userId/photos/$fileId")
            ref.putFile(imageUri).await()
            ref.downloadUrl.await().toString()
        } catch (e: Exception) {
            Log.e(TAG, "Fallback Firebase Storage profile/post upload failed", e)
            null
        }
    }

    suspend fun uploadChatImage(
        context: Context,
        imageUri: Uri,
        conversationId: String,
        userId: String
    ): String? {
        val cloudinaryUrl = CloudinaryUploader.uploadImage(context, imageUri)
        if (!cloudinaryUrl.isNullOrBlank()) return cloudinaryUrl

        return try {
            val fileId = "${UUID.randomUUID()}.jpg"
            val ref = FirebaseStorage.getInstance()
                .reference
                .child("conversations/$conversationId/$userId/$fileId")
            ref.putFile(imageUri).await()
            ref.downloadUrl.await().toString()
        } catch (e: Exception) {
            Log.e(TAG, "Fallback Firebase Storage chat upload failed", e)
            null
        }
    }
}
