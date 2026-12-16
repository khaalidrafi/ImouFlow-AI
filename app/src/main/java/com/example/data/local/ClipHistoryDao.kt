package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ClipHistoryDao {
    @Query("SELECT * FROM clip_history ORDER BY createdAtMs DESC LIMIT 200")
    fun observeClips(): Flow<List<ClipHistoryEntity>>

    @Query("SELECT * FROM clip_history WHERE id = :id LIMIT 1")
    suspend fun getClipById(id: Long): ClipHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertClip(clip: ClipHistoryEntity): Long

    @Query(
        "UPDATE clip_history SET uploadedToPhotos = :uploaded, photosMediaId = :mediaId, photosProductUrl = :productUrl, localDeleted = :localDeleted WHERE id = :id"
    )
    suspend fun updatePhotosStatus(
        id: Long,
        uploaded: Boolean,
        mediaId: String,
        productUrl: String,
        localDeleted: Boolean
    )

    @Query("UPDATE clip_history SET localDeleted = :localDeleted WHERE id = :id")
    suspend fun updateLocalDeleted(id: Long, localDeleted: Boolean)

    @Query("DELETE FROM clip_history WHERE id = :id")
    suspend fun deleteClipById(id: Long)

    @Query("DELETE FROM clip_history")
    suspend fun clearAll()
}
