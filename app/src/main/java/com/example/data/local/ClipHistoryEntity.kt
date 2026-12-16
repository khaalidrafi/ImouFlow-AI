package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "clip_history")
data class ClipHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val filename: String,
    val mediaStoreUri: String,
    val sourceMode: String,
    val aiTierUsed: String,
    val sizeBytes: Long,
    val durationSec: Int,
    val summary: String,
    val suspicious: Boolean,
    val uploadedToPhotos: Boolean = false,
    val photosMediaId: String = "",
    val photosProductUrl: String = "",
    val localDeleted: Boolean = false,
    val createdAtMs: Long = System.currentTimeMillis()
)
