package com.example.data.repository

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.local.SparkDatabase
import com.example.data.model.AppNotification
import com.example.data.model.Post
import com.example.data.model.PostComment
import com.example.data.model.UserProfile
import com.example.data.model.readEpochMillis
import com.example.data.model.readString
import com.example.data.model.toPostSafe
import com.example.util.MediaUploadHelper
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID

class FeedRepository(
    private val context: Context,
    private val firestore: FirebaseFirestore = FirebaseFirestore.getInstance(),
    private val database: SparkDatabase = SparkDatabase.getDatabase(context)
) {
    companion object {
        private const val TAG = "FeedRepository"
    }

    fun observePosts(currentUserId: String): Flow<List<Post>> = callbackFlow {
        val registration = firestore.collection("posts")
            .orderBy("createdAt", Query.Direction.DESCENDING)
            .limit(60)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    Log.w(TAG, "observePosts error: ${error.message}")
                    return@addSnapshotListener
                }
                val rawPosts = snapshot?.documents?.mapNotNull { it.toPostSafe() } ?: emptyList()
                trySend(rawPosts)
            }
        awaitClose { registration.remove() }
    }

    suspend fun fetchLikedPostIds(posts: List<Post>, currentUserId: String): Set<String> {
        if (currentUserId.isBlank() || posts.isEmpty()) return emptySet()
        val liked = mutableSetOf<String>()
        for (post in posts.take(40)) {
            try {
                val likeDoc = firestore.collection("posts")
                    .document(post.postId)
                    .collection("likes")
                    .document(currentUserId)
                    .get()
                    .await()
                if (likeDoc.exists()) liked.add(post.postId)
            } catch (_: Exception) {}
        }
        return liked
    }

    suspend fun createPost(
        author: UserProfile,
        caption: String,
        imageUri: Uri?,
        tags: List<String>
    ): Result<Post> {
        return try {
            val cleanCaption = caption.trim()
            if (cleanCaption.isBlank() && imageUri == null) {
                return Result.failure(IllegalArgumentException("Please write a caption or pick a photo."))
            }

            var uploadedImageUrl = ""
            if (imageUri != null) {
                uploadedImageUrl = MediaUploadHelper.uploadProfileOrPostImage(
                    context = context,
                    imageUri = imageUri,
                    userId = author.userId
                ) ?: return Result.failure(IllegalStateException("Image upload failed. Please try again."))
            }

            val postId = "post_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(8)}"
            val now = System.currentTimeMillis()
            val cleanTags = tags.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(5)

            val post = Post(
                postId = postId,
                authorId = author.userId,
                authorName = author.displayName,
                authorUsername = author.displayHandle,
                authorPhotoUrl = author.primaryPhotoUrl,
                authorCity = author.displayLocation,
                caption = cleanCaption,
                imageUrl = uploadedImageUrl,
                tags = cleanTags,
                likesCount = 0,
                commentsCount = 0,
                isLikedByMe = false,
                createdAt = now,
                updatedAt = now
            )

            val payload = mapOf(
                "postId" to post.postId,
                "authorId" to post.authorId,
                "authorName" to post.authorName,
                "authorUsername" to post.authorUsername,
                "authorPhotoUrl" to post.authorPhotoUrl,
                "authorCity" to post.authorCity,
                "caption" to post.caption,
                "imageUrl" to post.imageUrl,
                "tags" to post.tags,
                "likesCount" to 0,
                "commentsCount" to 0,
                "createdAt" to now,
                "updatedAt" to now
            )

            firestore.collection("posts").document(postId).set(payload).await()
            database.postDao().upsertPost(post)
            Result.success(post)
        } catch (e: Exception) {
            Log.e(TAG, "createPost failed", e)
            Result.failure(e)
        }
    }

    suspend fun toggleLike(post: Post, currentUser: UserProfile): Result<Boolean> {
        val uid = currentUser.userId
        if (uid.isBlank()) return Result.failure(IllegalStateException("Not signed in"))
        return try {
            val postRef = firestore.collection("posts").document(post.postId)
            val likeRef = postRef.collection("likes").document(uid)

            val nowLiked = firestore.runTransaction { tx ->
                val postSnap = tx.get(postRef)
                val likeSnap = tx.get(likeRef)
                val currentCount = (postSnap.getLong("likesCount") ?: 0L).toInt().coerceAtLeast(0)
                if (likeSnap.exists()) {
                    tx.delete(likeRef)
                    tx.update(postRef, "likesCount", (currentCount - 1).coerceAtLeast(0))
                    false
                } else {
                    tx.set(
                        likeRef,
                        mapOf(
                            "userId" to uid,
                            "userName" to currentUser.displayName,
                            "createdAt" to System.currentTimeMillis()
                        )
                    )
                    tx.update(postRef, "likesCount", currentCount + 1)
                    true
                }
            }.await()

            if (nowLiked && post.authorId.isNotBlank() && post.authorId != uid) {
                createInAppNotification(
                    targetUserId = post.authorId,
                    actor = currentUser,
                    type = AppNotification.TYPE_POST_LIKE,
                    title = "${currentUser.displayName} liked your post",
                    body = post.caption.ifBlank { "Shared photo post" }.take(80),
                    targetId = post.postId
                )
            }
            Result.success(nowLiked)
        } catch (e: Exception) {
            Log.e(TAG, "toggleLike failed", e)
            Result.failure(e)
        }
    }

    fun observeComments(postId: String): Flow<List<PostComment>> = callbackFlow {
        val reg = firestore.collection("posts")
            .document(postId)
            .collection("comments")
            .orderBy("createdAt", Query.Direction.ASCENDING)
            .limit(100)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val list = snapshot?.documents?.mapNotNull { doc ->
                    val data = doc.data ?: return@mapNotNull null
                    PostComment(
                        commentId = data.readString("commentId").ifBlank { doc.id },
                        postId = postId,
                        authorId = data.readString("authorId"),
                        authorName = data.readString("authorName").ifBlank { "Matang Connect Member" },
                        authorPhotoUrl = data.readString("authorPhotoUrl"),
                        text = data.readString("text"),
                        createdAt = data.readEpochMillis("createdAt")
                    )
                } ?: emptyList()
                trySend(list)
            }
        awaitClose { reg.remove() }
    }

    suspend fun addComment(post: Post, author: UserProfile, text: String): Result<Unit> {
        val clean = text.trim()
        if (clean.isBlank()) return Result.failure(IllegalArgumentException("Comment cannot be empty"))
        return try {
            val postRef = firestore.collection("posts").document(post.postId)
            val commentId = "cmt_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val commentRef = postRef.collection("comments").document(commentId)
            val now = System.currentTimeMillis()

            firestore.runTransaction { tx ->
                val postSnap = tx.get(postRef)
                val currentCount = (postSnap.getLong("commentsCount") ?: 0L).toInt().coerceAtLeast(0)
                tx.set(
                    commentRef,
                    mapOf(
                        "commentId" to commentId,
                        "postId" to post.postId,
                        "authorId" to author.userId,
                        "authorName" to author.displayName,
                        "authorPhotoUrl" to author.primaryPhotoUrl,
                        "text" to clean,
                        "createdAt" to now
                    )
                )
                tx.update(postRef, "commentsCount", currentCount + 1)
            }.await()

            if (post.authorId.isNotBlank() && post.authorId != author.userId) {
                createInAppNotification(
                    targetUserId = post.authorId,
                    actor = author,
                    type = AppNotification.TYPE_POST_COMMENT,
                    title = "${author.displayName} commented on your post",
                    body = clean.take(90),
                    targetId = post.postId
                )
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "addComment failed", e)
            Result.failure(e)
        }
    }

    suspend fun deletePost(postId: String): Result<Unit> {
        return try {
            firestore.collection("posts").document(postId).delete().await()
            database.postDao().deletePost(postId)
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "deletePost failed", e)
            Result.failure(e)
        }
    }

    private fun createInAppNotification(
        targetUserId: String,
        actor: UserProfile,
        type: String,
        title: String,
        body: String,
        targetId: String
    ) {
        val notifId = "notif_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        firestore.collection("notifications")
            .document(targetUserId)
            .collection("items")
            .document(notifId)
            .set(
                mapOf(
                    "notificationId" to notifId,
                    "userId" to targetUserId,
                    "actorId" to actor.userId,
                    "actorName" to actor.displayName,
                    "actorPhotoUrl" to actor.primaryPhotoUrl,
                    "type" to type,
                    "title" to title,
                    "body" to body,
                    "targetId" to targetId,
                    "isRead" to false,
                    "createdAt" to System.currentTimeMillis()
                )
            )
    }
}
