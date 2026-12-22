package com.medbox.app.nativeapp.data.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Room entity corresponding to IndexedDB `assistantMessages` store.
 */
@Entity(
    tableName = "assistant_messages",
    indices = [
        Index(value = ["created_at"], name = "idx_assistant_messages_created_at"),
        Index(value = ["session_id"], name = "idx_assistant_messages_session_id")
    ]
)
data class AssistantMessageEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: String,
    @ColumnInfo(name = "session_id")
    val sessionId: String? = null,
    @ColumnInfo(name = "role")
    val role: String,
    @ColumnInfo(name = "content")
    val content: String,
    @ColumnInfo(name = "blocks_json")
    val blocksJson: String? = null,
    @ColumnInfo(name = "tool_steps_json")
    val toolStepsJson: String? = null,
    @ColumnInfo(name = "reasoning")
    val reasoning: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long,
    @ColumnInfo(name = "extra_json")
    val extraJson: String? = null
)
