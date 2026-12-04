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

package io.locian.data.database

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import io.locian.data.database.dao.ContextMemoryDao
import io.locian.data.database.dao.ConversationDao
import io.locian.data.database.dao.DownloadedModelDao
import io.locian.data.database.dao.MessageDao
import io.locian.data.database.entities.ContextMemoryEntity
import io.locian.data.database.entities.ConversationEntity
import io.locian.data.database.entities.DownloadedModelEntity
import io.locian.data.database.entities.MessageEntity
import io.locian.data.database.entities.MessageFtsEntity

@Database(
    entities = [
        ConversationEntity::class,
        MessageEntity::class,
        MessageFtsEntity::class,
        ContextMemoryEntity::class,
        DownloadedModelEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class LocianDatabase : RoomDatabase() {
    abstract fun conversationDao(): ConversationDao
    abstract fun messageDao(): MessageDao
    abstract fun contextMemoryDao(): ContextMemoryDao
    abstract fun downloadedModelDao(): DownloadedModelDao

    companion object {
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `contextSummary` TEXT")
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `topicTags` TEXT")
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `preferredResponseLength` TEXT")
                db.execSQL("ALTER TABLE `conversations` ADD COLUMN `messageCount` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_conversations_updatedAt` ON `conversations` (`updatedAt`)")

                db.execSQL("DROP INDEX IF EXISTS `index_messages_conversationId`")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_messages_conversationId_timestamp` ON `messages` (`conversationId`, `timestamp`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `context_memories` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `conversationId` INTEGER,
                        `memoryType` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `keywords` TEXT NOT NULL,
                        `importance` REAL NOT NULL,
                        `accessCount` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL,
                        `lastAccessedAt` INTEGER NOT NULL,
                        FOREIGN KEY(`conversationId`) REFERENCES `conversations`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_context_memories_conversationId` ON `context_memories` (`conversationId`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_context_memories_memoryType_importance` ON `context_memories` (`memoryType`, `importance`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_context_memories_lastAccessedAt` ON `context_memories` (`lastAccessedAt`)"
                )

                db.execSQL(
                    "CREATE VIRTUAL TABLE IF NOT EXISTS `messages_fts` USING FTS4(`content` TEXT NOT NULL, content=`messages`)"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_BEFORE_UPDATE` BEFORE UPDATE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_BEFORE_DELETE` BEFORE DELETE ON `messages` BEGIN DELETE FROM `messages_fts` WHERE `docid`=OLD.`rowid`; END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_AFTER_UPDATE` AFTER UPDATE ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END"
                )
                db.execSQL(
                    "CREATE TRIGGER IF NOT EXISTS `room_fts_content_sync_messages_fts_AFTER_INSERT` AFTER INSERT ON `messages` BEGIN INSERT INTO `messages_fts`(`docid`, `content`) VALUES (NEW.`rowid`, NEW.`content`); END"
                )

                db.execSQL(
                    "UPDATE `conversations` SET `messageCount` = (SELECT COUNT(*) FROM `messages` WHERE `messages`.`conversationId` = `conversations`.`id`)"
                )
                db.execSQL("INSERT INTO `messages_fts`(`messages_fts`) VALUES('rebuild')")
            }
        }

        val PERFORMANCE_CALLBACK: Callback = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                runCatching { db.execSQL("PRAGMA synchronous = NORMAL") }
                runCatching { db.execSQL("PRAGMA temp_store = MEMORY") }
                runCatching { db.execSQL("PRAGMA cache_size = -4000") }
            }
        }
    }
}
