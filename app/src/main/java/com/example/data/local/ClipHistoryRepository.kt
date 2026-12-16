package com.example.data.local

import kotlinx.coroutines.flow.Flow

class ClipHistoryRepository(private val dao: ClipHistoryDao) {
    val clips: Flow<List<ClipHistoryEntity>> = dao.observeClips()

    suspend fun recordClip(clip: ClipHistoryEntity): Long = dao.insertClip(clip)

    suspend fun deleteClip(id: Long) = dao.deleteClipById(id)

    suspend fun clearHistory() = dao.clearAll()
}
