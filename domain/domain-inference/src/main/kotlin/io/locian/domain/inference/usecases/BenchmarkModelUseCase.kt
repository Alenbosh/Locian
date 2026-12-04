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
import io.locian.core.model.InferenceConfig
import io.locian.core.model.ModelBenchmarkMetrics
import io.locian.core.model.ModelInfo
import io.locian.domain.inference.repository.InferenceRepository
import javax.inject.Inject

class BenchmarkModelUseCase @Inject constructor(
    private val inferenceRepository: InferenceRepository
) {
    suspend operator fun invoke(model: ModelInfo): AppResult<ModelBenchmarkMetrics> {
        val path = model.localPath
            ?: return AppResult.Error(IllegalArgumentException("The model file is unavailable."))
        return inferenceRepository.benchmarkModel(path, CONFIG, PROMPT, MAX_STEPS)
    }

    companion object {
        const val PROMPT = "Explain how the water cycle works in four short paragraphs."
        const val MAX_STEPS = 128
        val CONFIG = InferenceConfig(
            temperature = 0f,
            minP = 0f,
            topP = 1f,
            repeatPenalty = 1f,
            contextLength = 2048,
            nThreads = 4,
            systemPrompt = ""
        )
    }
}
