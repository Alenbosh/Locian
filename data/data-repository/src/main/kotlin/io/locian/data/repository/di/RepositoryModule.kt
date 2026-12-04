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

package io.locian.data.repository.di

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.locian.data.database.LocianDatabase
import io.locian.data.database.dao.ContextMemoryDao
import io.locian.data.database.dao.ConversationDao
import io.locian.data.database.dao.DownloadedModelDao
import io.locian.data.database.dao.MessageDao
import io.locian.data.datastore.AppPreferences
import io.locian.data.network.ModelDownloader
import io.locian.data.repository.ChatRepositoryImpl
import io.locian.data.repository.DatabaseTransactionRunner
import io.locian.data.repository.InferenceRepositoryImpl
import io.locian.data.repository.ModelRepositoryImpl
import io.locian.data.repository.RoomTransactionRunner
import io.locian.domain.inference.repository.ChatRepository
import io.locian.domain.inference.repository.InferenceRepository
import io.locian.domain.inference.repository.ModelRepository
import io.locian.inference.InferenceEngine
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryBindsModule {

    @Binds
    @Singleton
    abstract fun bindInferenceRepository(impl: InferenceRepositoryImpl): InferenceRepository

    @Binds
    @Singleton
    abstract fun bindChatRepository(impl: ChatRepositoryImpl): ChatRepository

    @Binds
    @Singleton
    abstract fun bindModelRepository(impl: ModelRepositoryImpl): ModelRepository

    @Binds
    @Singleton
    abstract fun bindTransactionRunner(impl: RoomTransactionRunner): DatabaseTransactionRunner
}

@Module
@InstallIn(SingletonComponent::class)
object DataModule {

    @Provides
    @Singleton
    fun provideInferenceEngine(@ApplicationContext context: Context): InferenceEngine {
        return InferenceEngine(context.applicationInfo.nativeLibraryDir)
    }

    @Provides
    @Singleton
    fun provideLocianDatabase(@ApplicationContext context: Context): LocianDatabase {
        return Room.databaseBuilder(
            context,
            LocianDatabase::class.java,
            "locian.db"
        )
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .addMigrations(LocianDatabase.MIGRATION_1_2)
            .addCallback(LocianDatabase.PERFORMANCE_CALLBACK)
            .fallbackToDestructiveMigration()
            .build()
    }

    @Provides
    fun provideConversationDao(db: LocianDatabase): ConversationDao = db.conversationDao()

    @Provides
    fun provideMessageDao(db: LocianDatabase): MessageDao = db.messageDao()

    @Provides
    fun provideContextMemoryDao(db: LocianDatabase): ContextMemoryDao = db.contextMemoryDao()

    @Provides
    fun provideDownloadedModelDao(db: LocianDatabase): DownloadedModelDao = db.downloadedModelDao()

    @Provides
    @Singleton
    fun provideAppPreferences(@ApplicationContext context: Context): AppPreferences {
        return AppPreferences(context)
    }

    @Provides
    @Singleton
    fun provideModelDownloader(): ModelDownloader = ModelDownloader()
}
