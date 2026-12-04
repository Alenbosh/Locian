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

package io.locian.feature.models

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import io.locian.core.common.AppResult
import io.locian.core.model.ModelBenchmarkMetrics
import io.locian.core.model.ModelInfo
import io.locian.domain.inference.repository.ModelRepository
import io.locian.domain.inference.usecases.BenchmarkModelUseCase
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class BenchmarkResult(
    val model: ModelInfo,
    val metrics: AppResult<ModelBenchmarkMetrics>
)

data class BenchmarkUiState(
    val runningModel: ModelInfo? = null,
    val cancelling: Boolean = false,
    val results: List<BenchmarkResult> = emptyList()
)

@HiltViewModel
class BenchmarkViewModel @Inject constructor(
    modelRepository: ModelRepository,
    private val benchmarkModel: BenchmarkModelUseCase
) : ViewModel() {
    val installedModels = modelRepository.getDownloadedModels()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _uiState = MutableStateFlow(BenchmarkUiState())
    val uiState = _uiState.asStateFlow()
    private var runJob: Job? = null

    fun runComparison(first: ModelInfo, second: ModelInfo) {
        if (runJob?.isActive == true || _uiState.value.runningModel != null ||
            first.localPath == second.localPath
        ) return

        runJob = viewModelScope.launch {
            _uiState.value = BenchmarkUiState(runningModel = first)
            try {
                for (model in listOf(first, second)) {
                    _uiState.update { it.copy(runningModel = model) }
                    val result = BenchmarkResult(model, benchmarkModel(model))
                    _uiState.update { it.copy(results = it.results + result) }
                }
            } finally {
                _uiState.update { it.copy(runningModel = null) }
            }
        }
    }

    fun cancelComparison() {
        if (_uiState.value.runningModel == null) return
        _uiState.update { it.copy(cancelling = true) }
        runJob?.cancel()
    }
}
