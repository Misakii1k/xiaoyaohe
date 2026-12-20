package com.medbox.app.nativeapp.data.repository

import androidx.room.withTransaction
import com.medbox.app.nativeapp.data.MedboxDatabase
import com.medbox.app.nativeapp.data.entity.AssistantMessageEntity
import kotlinx.coroutines.flow.Flow

class AssistantRepository(
    private val db: MedboxDatabase
) {
    private val dao = db.assistantMessageDao()

    fun observeAllMessages(): Flow<List<AssistantMessageEntity>> = dao.observeAll()
    fun observeSessionMessages(sessionId: String): Flow<List<AssistantMessageEntity>> =
        dao.observeBySession(sessionId)

    suspend fun listAllMessages(): List<AssistantMessageEntity> = dao.listAll()

    suspend fun appendMessage(message: AssistantMessageEntity, keepLimit: Int = DEFAULT_HISTORY_LIMIT) {
        db.withTransaction {
            dao.upsert(message)
            dao.pruneToRecent(keepLimit)
        }
    }

    suspend fun deleteSession(sessionId: String): Int = dao.deleteBySession(sessionId)

    companion object {
        const val DEFAULT_HISTORY_LIMIT = 200
    }
}
