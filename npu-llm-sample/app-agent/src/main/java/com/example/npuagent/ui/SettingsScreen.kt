package com.example.npuagent.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.npuagent.engine.AgentModelRegistry
import com.example.npuagent.engine.ModelInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    onStartAgent: (() -> Unit)? = null,
    onStopAgent: (() -> Unit)? = null,
    isAgentInitialized: StateFlow<Boolean> = MutableStateFlow(false),
    downloadProgressState: StateFlow<Float?> = MutableStateFlow(null),
    initErrorState: StateFlow<String?> = MutableStateFlow(null)
) {
    val scrollState = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // ── Header ──
        Text(
            text = "설정",
            style = MaterialTheme.typography.headlineMedium,
            fontWeight = FontWeight.Bold
        )

        // ═══════════════════════════════════════
        // Model Selection
        // ═══════════════════════════════════════
        SectionHeader("모델 선택")

        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AgentModelRegistry.models.forEach { model ->
                ModelSelectionCard(
                    model = model,
                    isSelected = model.id == viewModel.selectedModelId,
                    isDownloaded = viewModel.isModelDownloaded(model),
                    onSelect = { viewModel.selectModel(model.id) }
                )
            }
        }

        HorizontalDivider()

        // ═══════════════════════════════════════
        // ModelConfig Section
        // ═══════════════════════════════════════
        SectionHeader("모델 설정 (ModelConfig)")

        // n_ctx: Preset chips
        SettingLabel("n_ctx (컨텍스트 길이)")
        PresetChipRow(
            options = listOf(512, 1024, 2048, 4096),
            selected = viewModel.nCtx,
            onSelect = { viewModel.updateNCtx(it) },
            labelSuffix = ""
        )

        // n_threads: Slider
        SettingLabel("n_threads (스레드 수): ${viewModel.nThreads}")
        Slider(
            value = viewModel.nThreads.toFloat(),
            onValueChange = { viewModel.updateNThreads(it.roundToInt()) },
            valueRange = 1f..8f,
            steps = 6,
            modifier = Modifier.fillMaxWidth()
        )

        // n_batch: Preset chips
        SettingLabel("n_batch (배치 크기)")
        PresetChipRow(
            options = listOf(128, 256, 512, 1024),
            selected = viewModel.nBatch,
            onSelect = { viewModel.updateNBatch(it) },
            labelSuffix = ""
        )

        // flash_attn: Switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("flash_attn (플래시 어텐션)", style = MaterialTheme.typography.bodyLarge)
            Switch(
                checked = viewModel.flashAttn,
                onCheckedChange = { viewModel.updateFlashAttn(it) }
            )
        }

        // kv_cache_type: Segmented buttons via FilterChips
        SettingLabel("kv_cache_type (KV 캐시 타입)")
        KvCacheSegmentedRow(
            selected = viewModel.kvCacheType,
            onSelect = { viewModel.updateKvCacheType(it) }
        )

        HorizontalDivider()

        // ═══════════════════════════════════════
        // GenerateConfig Section
        // ═══════════════════════════════════════
        SectionHeader("생성 설정 (GenerateConfig)")

        // max_tokens
        SettingLabel("max_tokens: ${viewModel.maxTokens}")
        Slider(
            value = viewModel.maxTokens.toFloat(),
            onValueChange = { viewModel.updateMaxTokens(it.roundToInt()) },
            valueRange = 64f..4096f,
            modifier = Modifier.fillMaxWidth()
        )

        // temperature
        SettingLabel("temperature: ${"%.1f".format(viewModel.temperature)}")
        Slider(
            value = viewModel.temperature,
            onValueChange = {
                viewModel.updateTemperature((it * 10).roundToInt() / 10f)
            },
            valueRange = 0f..2f,
            steps = 19,
            modifier = Modifier.fillMaxWidth()
        )

        // top_k
        SettingLabel("top_k: ${viewModel.topK}")
        Slider(
            value = viewModel.topK.toFloat(),
            onValueChange = { viewModel.updateTopK(it.roundToInt()) },
            valueRange = 1f..100f,
            steps = 98,
            modifier = Modifier.fillMaxWidth()
        )

        // top_p
        SettingLabel("top_p: ${"%.2f".format(viewModel.topP)}")
        Slider(
            value = viewModel.topP,
            onValueChange = {
                viewModel.updateTopP((it * 20).roundToInt() / 20f)
            },
            valueRange = 0f..1f,
            steps = 19,
            modifier = Modifier.fillMaxWidth()
        )

        // seed
        SettingLabel("seed (시드)")
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = viewModel.seed.toString(),
                onValueChange = { text ->
                    text.toIntOrNull()?.let { viewModel.updateSeed(it) }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.weight(1f),
                singleLine = true
            )
            OutlinedButton(onClick = { viewModel.randomizeSeed() }) {
                Text("랜덤")
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // ═══════════════════════════════════════
        // Save Button
        // ═══════════════════════════════════════
        Button(
            onClick = { viewModel.saveSettings() },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("설정 적용", style = MaterialTheme.typography.titleMedium)
        }

        Spacer(modifier = Modifier.height(12.dp))

        // ═══════════════════════════════════════
        // Agent Start / Stop Button
        // ═══════════════════════════════════════
        if (onStartAgent != null) {
            val isInitialized by isAgentInitialized.collectAsState()
            val downloadProgress by downloadProgressState.collectAsState()
            val initError by initErrorState.collectAsState()

            if (downloadProgress != null) {
                LinearProgressIndicator(
                    progress = { downloadProgress!! },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "모델 다운로드 중... ${((downloadProgress ?: 0f) * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            if (initError != null) {
                Text(
                    initError!!,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }

            Button(
                onClick = {
                    viewModel.saveSettings()
                    if (!isInitialized) onStartAgent() else onStopAgent?.invoke()
                },
                modifier = Modifier.fillMaxWidth(),
                colors = if (isInitialized)
                    ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.buttonColors()
            ) {
                Text(
                    if (isInitialized) "에이전트 중지" else "에이전트 시작",
                    style = MaterialTheme.typography.titleMedium
                )
            }
        }

        Spacer(modifier = Modifier.height(32.dp))
    }
}

// ═════════════════════════════════════════════════
// Composable helpers
// ═════════════════════════════════════════════════

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary
    )
}

@Composable
private fun SettingLabel(text: String) {
    Text(text = text, style = MaterialTheme.typography.bodyLarge)
}

@Composable
private fun ModelSelectionCard(
    model: ModelInfo,
    isSelected: Boolean,
    isDownloaded: Boolean,
    onSelect: () -> Unit
) {
    val borderColor = if (isSelected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = isSelected,
                onClick = onSelect,
                role = Role.RadioButton
            ),
        border = BorderStroke(
            width = if (isSelected) 2.dp else 1.dp,
            color = borderColor
        ),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            RadioButton(selected = isSelected, onClick = null)
            Spacer(modifier = Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${model.parameterSize} | ${model.quantization} | ${model.fileSizeMb}MB",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "라이선스: ${model.license}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = model.description,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                DownloadStatusChip(isDownloaded)
            }
        }
    }
}

@Composable
private fun DownloadStatusChip(isDownloaded: Boolean) {
    val (text, color) = if (isDownloaded) {
        "다운로드됨" to MaterialTheme.colorScheme.tertiary
    } else {
        "다운로드 필요" to MaterialTheme.colorScheme.error
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = color,
        fontWeight = FontWeight.Bold
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PresetChipRow(
    options: List<Int>,
    selected: Int,
    onSelect: (Int) -> Unit,
    labelSuffix: String
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { value ->
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text("$value$labelSuffix") }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KvCacheSegmentedRow(selected: String, onSelect: (String) -> Unit) {
    val options = listOf("f16" to "F16", "q8_0" to "Q8_0", "q4_0" to "Q4_0")
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text(label) }
            )
        }
    }
}
