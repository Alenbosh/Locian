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

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.locian.core.common.AppResult
import io.locian.core.common.Formatters
import io.locian.core.model.ModelInfo
import io.locian.domain.inference.usecases.BenchmarkModelUseCase
import java.text.NumberFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BenchmarkScreen(
    viewModel: BenchmarkViewModel,
    onNavigateBack: () -> Unit
) {
    val installedModels by viewModel.installedModels.collectAsStateWithLifecycle()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val models = installedModels.orEmpty().filter { it.localPath != null }.distinctBy { it.localPath }
    var firstId by rememberSaveable { mutableStateOf<String?>(null) }
    var secondId by rememberSaveable { mutableStateOf<String?>(null) }
    val first = models.find { it.id == firstId }
    val second = models.find { it.id == secondId }
    val runningModel = state.runningModel

    BackHandler(enabled = runningModel != null) { viewModel.cancelComparison() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Model benchmarks") },
                navigationIcon = {
                    IconButton(
                        onClick = if (runningModel != null) viewModel::cancelComparison else onNavigateBack,
                        enabled = runningModel == null || !state.cancelling
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (runningModel != null) "Cancel benchmark" else "Back"
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                "CPU · ${BenchmarkModelUseCase.CONFIG.nThreads} threads · " +
                    "${BenchmarkModelUseCase.CONFIG.contextLength} context tokens · " +
                    "Up to ${BenchmarkModelUseCase.MAX_STEPS} generation steps per model"
            )
            Text(
                "Time to first token measures inference after model loading and prompt preparation.",
                style = MaterialTheme.typography.bodyMedium
            )

            Text(
                "Prompt “${BenchmarkModelUseCase.PROMPT}”",
                style = MaterialTheme.typography.bodyMedium
            )

            when {
                installedModels == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                models.size < 2 -> Text("Download or import two models in Model Manager to compare them.")
                else -> {
                    ModelPicker("First model", first, models.filter { it != second }, runningModel == null) {
                        firstId = it.id
                    }
                    ModelPicker("Second model", second, models.filter { it != first }, runningModel == null) {
                        secondId = it.id
                    }
                }
            }

            if (runningModel != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(if (state.cancelling) "Cancelling benchmark…" else "Benchmarking ${runningModel.name}…")
                OutlinedButton(onClick = viewModel::cancelComparison, enabled = !state.cancelling) {
                    Text("Cancel")
                }
            } else if (models.size >= 2) {
                Button(
                    onClick = { if (first != null && second != null) viewModel.runComparison(first, second) },
                    enabled = first != null && second != null
                ) {
                    Text("Run comparison")
                }
            }
            if (runningModel == null && state.cancelling) Text("Benchmark cancelled.")

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                for (result in state.results) {
                    BenchmarkResultCard(result, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun ModelPicker(
    label: String,
    selected: ModelInfo?,
    options: List<ModelInfo>,
    enabled: Boolean,
    onSelect: (ModelInfo) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        OutlinedButton(onClick = { expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
            Text(selected?.name ?: "Select model")
        }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            for (model in options) {
                DropdownMenuItem(
                    text = { Text(model.name) },
                    onClick = {
                        expanded = false
                        onSelect(model)
                    }
                )
            }
        }
    }
}

@Composable
private fun BenchmarkResultCard(result: BenchmarkResult, modifier: Modifier = Modifier) {
    Card(modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(result.model.name, style = MaterialTheme.typography.titleSmall)
            when (val metrics = result.metrics) {
                is AppResult.Success -> {
                    Text(Formatters.formatTokensPerSecond(metrics.data.tokensPerSecond))
                    val number = NumberFormat.getNumberInstance().apply { maximumFractionDigits = 1 }
                    Text(
                        "${number.format(metrics.data.timeToFirstTokenMs)} ms to first token",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                is AppResult.Error -> Text(metrics.message, color = MaterialTheme.colorScheme.error)
                AppResult.Loading -> Unit
            }
        }
    }
}
