package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

object CloudinaryUploader {
    private const val CLOUD_NAME = "onhc4lut"
    private const val UPLOAD_PRESET = "sparkmeet_profile"
    private const val UPLOAD_URL = "https://api.cloudinary.com/v1_1/$CLOUD_NAME/image/upload"

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    suspend fun uploadImage(context: Context, imageUri: Uri): String? = withContext(Dispatchers.IO) {
        android.util.Log.i("CloudinaryUploader", "[PHOTO_UPLOAD_STARTED] Initiating Cloudinary photo upload (unsigned preset)")
        try {
            val compressedBytes = compressImage(context, imageUri) ?: run {
                android.util.Log.e("CloudinaryUploader", "[PHOTO_UPLOAD_FAILED] Failed to compress image")
                return@withContext null
            }

            val requestBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("upload_preset", UPLOAD_PRESET)
                .addFormDataPart(
                    "file",
                    "profile_photo.jpg",
                    compressedBytes.toRequestBody("image/jpeg".toMediaTypeOrNull())
                )
                .build()

            val request = Request.Builder()
                .url(UPLOAD_URL)
                .post(requestBody)
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val errorBody = response.body?.string() ?: ""
                    android.util.Log.e("CloudinaryUploader", "[PHOTO_UPLOAD_FAILED] Code ${response.code}: $errorBody")
                    return@withContext null
                }

                val responseBodyStr = response.body?.string() ?: return@withContext null
                val json = JSONObject(responseBodyStr)
                val rawSecureUrl = json.optString("secure_url", "")

                val secureUrl = if (rawSecureUrl.startsWith("https://")) {
                    rawSecureUrl
                } else if (rawSecureUrl.startsWith("http://")) {
                    rawSecureUrl.replace("http://", "https://")
                } else {
                    ""
                }

                if (secureUrl.isNotEmpty()) {
                    android.util.Log.i("CloudinaryUploader", "[PHOTO_UPLOAD_SUCCESS] Photo uploaded successfully")
                    secureUrl
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            android.util.Log.e("CloudinaryUploader", "[PHOTO_UPLOAD_FAILED] Exception during upload: ${e.message}", e)
            null
        }
    }

    private fun compressImage(context: Context, imageUri: Uri): ByteArray? {
        return try {
            val inputStream = context.contentResolver.openInputStream(imageUri) ?: return null

            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(inputStream, null, options)
            inputStream.close()

            val origWidth = options.outWidth
            val origHeight = options.outHeight

            if (origWidth <= 0 || origHeight <= 0) return null

            val maxDimension = 1080
            var inSampleSize = 1
            if (origHeight > maxDimension || origWidth > maxDimension) {
                val halfHeight = origHeight / 2
                val halfWidth = origWidth / 2
                while (halfHeight / inSampleSize >= maxDimension && halfWidth / inSampleSize >= maxDimension) {
                    inSampleSize *= 2
                }
            }

            val decodeStream = context.contentResolver.openInputStream(imageUri) ?: return null
            val decodeOptions = BitmapFactory.Options().apply {
                this.inSampleSize = inSampleSize
            }
            val bitmap = BitmapFactory.decodeStream(decodeStream, null, decodeOptions)
            decodeStream.close()

            if (bitmap == null) return null

            val scaledBitmap = if (bitmap.width > maxDimension || bitmap.height > maxDimension) {
                val scale = maxDimension.toFloat() / Math.max(bitmap.width, bitmap.height)
                val newW = (bitmap.width * scale).toInt()
                val newH = (bitmap.height * scale).toInt()
                Bitmap.createScaledBitmap(bitmap, newW, newH, true)
            } else {
                bitmap
            }

            val byteArrayOutputStream = ByteArrayOutputStream()
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, 82, byteArrayOutputStream)
            val bytes = byteArrayOutputStream.toByteArray()

            if (scaledBitmap != bitmap) {
                scaledBitmap.recycle()
            }
            bitmap.recycle()

            bytes
        } catch (e: Exception) {
            android.util.Log.e("CloudinaryUploader", "Error compressing image", e)
            null
        }
    }
}
