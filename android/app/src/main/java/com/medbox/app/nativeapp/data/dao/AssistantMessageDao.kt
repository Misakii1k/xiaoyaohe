package com.medbox.app.nativeapp.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.medbox.app.nativeapp.data.entity.AssistantMessageEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface AssistantMessageDao {
    @Query("SELECT * FROM assistant_messages ORDER BY created_at ASC, id ASC")
    fun observeAll(): Flow<List<AssistantMessageEntity>>

    @Query("SELECT * FROM assistant_messages WHERE session_id = :sessionId ORDER BY created_at ASC, id ASC")
    fun observeBySession(sessionId: String): Flow<List<AssistantMessageEntity>>

    @Query("SELECT * FROM assistant_messages ORDER BY created_at ASC, id ASC")
    suspend fun listAll(): List<AssistantMessageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: AssistantMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<AssistantMessageEntity>)

    @Query("DELETE FROM assistant_messages WHERE session_id = :sessionId")
    suspend fun deleteBySession(sessionId: String): Int

    @Query(
        """
        DELETE FROM assistant_messages
        WHERE id NOT IN (
            SELECT id FROM assistant_messages ORDER BY created_at DESC, id DESC LIMIT :keepLimit
        )
        """
    )
    suspend fun pruneToRecent(keepLimit: Int = 200): Int

    @Query("SELECT COUNT(*) FROM assistant_messages")
    suspend fun countAll(): Int
}
