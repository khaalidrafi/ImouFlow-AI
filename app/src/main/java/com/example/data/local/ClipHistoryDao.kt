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

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertClip(clip: ClipHistoryEntity): Long

    @Query("DELETE FROM clip_history WHERE id = :id")
    suspend fun deleteClipById(id: Long)

    @Query("DELETE FROM clip_history")
    suspend fun clearAll()
}
