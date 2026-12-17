package com.example.data.local

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.example.data.model.ChatMessage
import com.example.data.model.Post
import com.example.data.model.UserProfile

@Database(
    entities = [UserProfile::class, Post::class, ChatMessage::class],
    version = 19,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class SparkDatabase : RoomDatabase() {
    abstract fun userProfileDao(): UserProfileDao
    abstract fun postDao(): PostDao
    abstract fun chatDao(): ChatDao

    companion object {
        private const val TAG = "SparkDatabase"
        private const val DB_NAME = "sparkmeet_database"

        @Volatile
        private var INSTANCE: SparkDatabase? = null

        fun getDatabase(context: Context): SparkDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = buildDatabaseSafely(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }

        private fun buildDatabaseSafely(appContext: Context): SparkDatabase {
            return try {
                Room.databaseBuilder(
                    appContext,
                    SparkDatabase::class.java,
                    DB_NAME
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
                    .build()
            } catch (e: Exception) {
                Log.e(TAG, "Error building SparkDatabase, resetting cache db", e)
                try {
                    appContext.deleteDatabase(DB_NAME)
                } catch (_: Exception) {}
                Room.databaseBuilder(
                    appContext,
                    SparkDatabase::class.java,
                    DB_NAME
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
            }
        }
    }
}
