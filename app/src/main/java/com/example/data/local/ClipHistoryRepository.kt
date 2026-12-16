package com.example.data.local

import kotlinx.coroutines.flow.Flow

class ClipHistoryRepository(private val dao: ClipHistoryDao) {
    val clips: Flow<List<ClipHistoryEntity>> = dao.observeClips()

    suspend fun getClipById(id: Long): ClipHistoryEntity? = dao.getClipById(id)

    suspend fun recordClip(clip: ClipHistoryEntity): Long = dao.insertClip(clip)

    suspend fun markPhotosUploaded(
        id: Long,
        mediaId: String,
        productUrl: String,
        localDeleted: Boolean
    ) = dao.updatePhotosStatus(
        id = id,
        uploaded = true,
        mediaId = mediaId,
        productUrl = productUrl,
        localDeleted = localDeleted
    )

    suspend fun markLocalDeleted(id: Long, deleted: Boolean) = dao.updateLocalDeleted(id, deleted)

    suspend fun deleteClip(id: Long) = dao.deleteClipById(id)

    suspend fun clearHistory() = dao.clearAll()
}
