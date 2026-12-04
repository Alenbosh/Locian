// SPDX-License-Identifier: Apache-2.0
// Copyright (c) 2026 Aman Kumar. All rights reserved.
//
// Licensed under the Apache License, Version 2.0 (the "License");
// you may not use this file except in compliance with the License.
// You may obtain a copy of the License at
//
//     http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing, software
// distributed under the License is distributed on an "AS IS" BASIS,
// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
// See the License for the specific language governing permissions and
// limitations under the License.

package io.locian.data.database.entities

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey
import io.locian.core.model.ChatMessage
import io.locian.core.model.ChatRole
import io.locian.core.model.ContextMemory
import io.locian.core.model.Conversation
import io.locian.core.model.MemoryType
import io.locian.core.model.ResponseLength

@Entity(
    tableName = "conversations",
    indices = [Index("updatedAt")]
)
data class ConversationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val modelId: String,
    val systemPrompt: String?,
    val contextSummary: String? = null,
    val topicTags: String? = null,
    val preferredResponseLength: String? = null,
    val messageCount: Int = 0,
    val createdAt: Long,
    val updatedAt: Long
) {
    fun toDomain(): Conversation = Conversation(
        id = id,
        title = title,
        modelId = modelId,
        systemPrompt = systemPrompt,
        contextSummary = contextSummary,
        topicTags = topicTags
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: emptyList(),
        preferredResponseLength = preferredResponseLength?.let { raw ->
            ResponseLength.entries.firstOrNull { it.name == raw }
        },
        messageCount = messageCount,
        createdAt = createdAt,
        updatedAt = updatedAt
    )

    companion object {
        fun fromDomain(conv: Conversation): ConversationEntity = ConversationEntity(
            id = conv.id,
            title = conv.title,
            modelId = conv.modelId,
            systemPrompt = conv.systemPrompt,
            contextSummary = conv.contextSummary,
            topicTags = conv.topicTags.takeIf { it.isNotEmpty() }?.joinToString(","),
            preferredResponseLength = conv.preferredResponseLength?.name,
            messageCount = conv.messageCount,
            createdAt = conv.createdAt,
            updatedAt = conv.updatedAt
        )
    }
}

@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index(value = ["conversationId", "timestamp"])]
)
data class MessageEntity(
    @PrimaryKey
    val id: String,
    val conversationId: Long,
    val role: String,
    val content: String,
    val timestamp: Long,
    val tokensPerSecond: Float?,
    val timeToFirstTokenMs: Long?,
    val totalTokens: Int?
) {
    fun toDomain(): ChatMessage = ChatMessage(
        id = id,
        conversationId = conversationId,
        role = try { ChatRole.valueOf(role) } catch (e: Exception) { ChatRole.USER },
        content = content,
        timestamp = timestamp,
        tokensPerSecond = tokensPerSecond,
        timeToFirstTokenMs = timeToFirstTokenMs,
        totalTokens = totalTokens
    )

    companion object {
        fun fromDomain(msg: ChatMessage): MessageEntity = MessageEntity(
            id = msg.id,
            conversationId = msg.conversationId,
            role = msg.role.name,
            content = msg.content,
            timestamp = msg.timestamp,
            tokensPerSecond = msg.tokensPerSecond,
            timeToFirstTokenMs = msg.timeToFirstTokenMs,
            totalTokens = msg.totalTokens
        )
    }
}

@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "messages_fts")
data class MessageFtsEntity(
    val content: String
)

@Entity(
    tableName = "context_memories",
    foreignKeys = [
        ForeignKey(
            entity = ConversationEntity::class,
            parentColumns = ["id"],
            childColumns = ["conversationId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index("conversationId"),
        Index(value = ["memoryType", "importance"]),
        Index("lastAccessedAt")
    ]
)
data class ContextMemoryEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val conversationId: Long? = null,
    val memoryType: String,
    val content: String,
    val keywords: String,
    val importance: Float,
    val accessCount: Int = 0,
    val createdAt: Long,
    val lastAccessedAt: Long
) {
    fun toDomain(): ContextMemory = ContextMemory(
        id = id,
        conversationId = conversationId,
        memoryType = try { MemoryType.valueOf(memoryType) } catch (e: Exception) { MemoryType.FACT },
        content = content,
        keywords = keywords.split(" ").filter { it.isNotBlank() },
        importance = importance,
        accessCount = accessCount,
        createdAt = createdAt,
        lastAccessedAt = lastAccessedAt
    )

    companion object {
        fun fromDomain(memory: ContextMemory): ContextMemoryEntity = ContextMemoryEntity(
            id = memory.id,
            conversationId = memory.conversationId,
            memoryType = memory.memoryType.name,
            content = memory.content,
            keywords = memory.keywords.joinToString(" "),
            importance = memory.importance,
            accessCount = memory.accessCount,
            createdAt = memory.createdAt,
            lastAccessedAt = memory.lastAccessedAt
        )
    }
}
