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

package io.locian.domain.inference.usecases

import io.locian.core.common.AppResult
import io.locian.core.model.ChatMessage
import io.locian.core.model.InferenceConfig
import io.locian.core.model.ModelBenchmarkMetrics
import io.locian.core.model.ModelInfo
import io.locian.domain.inference.repository.InferenceRepository
import io.locian.domain.inference.repository.InferenceRequest
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkModelUseCaseTest {
    private val model = ModelInfo(
        id = "test",
        name = "Test model",
        description = "",
        repoId = "",
        filename = "test.gguf",
        downloadUrl = "",
        sizeBytes = 0,
        localPath = "/models/test.gguf"
    )

    @Test
    fun `runs the same workload for both models`() = runBlocking {
        val workloads = mutableListOf<Triple<InferenceConfig, String, Int>>()
        val paths = mutableListOf<String>()
        val expected = AppResult.Success(ModelBenchmarkMetrics(12f, 110f))
        val repository = object : BenchmarkRepository() {
            override suspend fun benchmarkModel(
                modelPath: String,
                config: InferenceConfig,
                prompt: String,
                maxSteps: Int
            ): AppResult<ModelBenchmarkMetrics> {
                paths += modelPath
                workloads += Triple(config, prompt, maxSteps)
                return expected
            }
        }
        val benchmark = BenchmarkModelUseCase(repository)

        assertEquals(expected, benchmark(model))
        assertEquals(expected, benchmark(model.copy(id = "other", localPath = "/models/other.gguf")))
        assertEquals(listOf("/models/test.gguf", "/models/other.gguf"), paths)
        assertEquals(1, workloads.distinct().size)
        assertEquals(128, workloads.first().third)
    }

    @Test
    fun `reports a missing model path before starting inference`() = runBlocking {
        val benchmark = BenchmarkModelUseCase(BenchmarkRepository())

        assertTrue(benchmark(model.copy(localPath = null)) is AppResult.Error)
    }

    private open class BenchmarkRepository : InferenceRepository {
        override suspend fun benchmarkModel(
            modelPath: String,
            config: InferenceConfig,
            prompt: String,
            maxSteps: Int
        ): AppResult<ModelBenchmarkMetrics> = error("Unexpected benchmark")

        override fun isModelLoaded(): Boolean = error("Unexpected call")
        override suspend fun loadModel(modelPath: String, config: InferenceConfig): AppResult<Boolean> =
            error("Unexpected call")

        override fun streamResponse(prompt: String): Flow<String> = error("Unexpected call")
        override fun streamResponse(request: InferenceRequest): Flow<String> = error("Unexpected call")
        override fun isSessionSyncedFor(conversationId: Long?): Boolean = error("Unexpected call")
        override fun syncConversationContext(
            conversationId: Long?,
            systemPrompt: String?,
            history: List<ChatMessage>
        ): Unit = error("Unexpected call")

        override fun markSessionConversation(conversationId: Long?): Unit = error("Unexpected call")
        override fun stopGeneration(): Unit = error("Unexpected call")
        override fun clearSessionMessages(): Unit = error("Unexpected call")
        override fun getTokensPerSecond(): Float = error("Unexpected call")
        override fun getTimeToFirstTokenMs(): Long = error("Unexpected call")
        override fun getContextSizeUsed(): Int = error("Unexpected call")
        override fun unloadModel(): Unit = error("Unexpected call")
    }
}
