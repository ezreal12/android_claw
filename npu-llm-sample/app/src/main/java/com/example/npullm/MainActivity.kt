package com.example.npullm

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private val llmEngine = LlmEngine()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    LlmScreen(llmEngine)
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        llmEngine.release()
    }
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun LlmScreen(engine: LlmEngine) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // 모델 선택 상태
    var selectedModelIndex by remember { mutableIntStateOf(0) } // 벤치마킹: 첫 번째 모델부터
    val selectedModel = ModelRegistry.models[selectedModelIndex]
    var expanded by remember { mutableStateOf(false) }

    // 다운로드 상태
    var isDownloaded by remember {
        mutableStateOf(ModelDownloader.isDownloaded(context, ModelRegistry.models[0]))
    }
    var downloadProgress by remember { mutableFloatStateOf(0f) }
    var isDownloading by remember { mutableStateOf(false) }

    // 모델 변경 시 다운로드 상태 갱신
    LaunchedEffect(selectedModelIndex) {
        isDownloaded = ModelDownloader.isDownloaded(
            context, ModelRegistry.models[selectedModelIndex]
        )
        downloadProgress = 0f
    }

    // 생성 관련 상태
    var prompt by remember { mutableStateOf("What are the three largest countries in the world by area? List them with approximate sizes.") }
    var maxTokens by remember { mutableStateOf("256") }
    var response by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("대기") }
    var isLoading by remember { mutableStateOf(false) }
    var isGenerating by remember { mutableStateOf(false) }
    var perfInfo by remember { mutableStateOf(PerfInfo()) }
    var generateJob by remember { mutableStateOf<Job?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 제목
        Text(
            text = "NPU LLM Sample",
            style = MaterialTheme.typography.headlineMedium
        )

        HorizontalDivider()

        // 모델 선택 (클릭하면 다이얼로그로 목록 표시)
        Box(modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = "${selectedModel.displayName} (${selectedModel.parameterSize})",
                onValueChange = {},
                readOnly = true,
                label = { Text("모델 선택 (터치하여 변경)") },
                modifier = Modifier.fillMaxWidth()
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable { expanded = true }
            )
        }

        if (expanded) {
            AlertDialog(
                onDismissRequest = { expanded = false },
                title = { Text("모델 선택") },
                text = {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        ModelRegistry.models.forEachIndexed { index, model ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        selectedModelIndex = index
                                        expanded = false
                                    }
                                    .padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = model.displayName,
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = if (index == selectedModelIndex)
                                            MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        text = "${model.fileSizeMb}MB | ${model.quantization} | ${model.license}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (index < ModelRegistry.models.lastIndex) {
                                HorizontalDivider()
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = { expanded = false }) { Text("닫기") }
                }
            )
        }

        // 모델 정보 표시
        Text(
            text = "${selectedModel.fileSizeMb}MB | ${selectedModel.quantization} | ${selectedModel.license}",
            style = MaterialTheme.typography.bodyMedium
        )
        Text(
            text = selectedModel.description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // 다운로드 상태 + 버튼
        if (isDownloading) {
            LinearProgressIndicator(
                progress = { downloadProgress },
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                text = "다운로드 중... ${(downloadProgress * 100).toInt()}%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.tertiary
            )
        } else if (isDownloaded) {
            Text(
                text = "✓ 다운로드됨",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        } else {
            Button(
                onClick = {
                    scope.launch {
                        isDownloading = true
                        downloadProgress = 0f
                        val result = ModelDownloader.download(
                            context,
                            selectedModel
                        ) { progress ->
                            downloadProgress = progress
                        }
                        isDownloading = false
                        isDownloaded = result.isSuccess
                    }
                }
            ) {
                Text("다운로드 (${selectedModel.fileSizeMb}MB)")
            }
        }

        // NPU 모드 표시 (NPU 전용, 변경 불가)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text("NPU 전용 모드", style = MaterialTheme.typography.bodyMedium)
            Text(
                "ON",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium
            )
        }

        HorizontalDivider()

        // 벤치마크 프롬프트 선택 버튼
        Text("벤치마크 프롬프트", style = MaterialTheme.typography.titleSmall)
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val p1 = "What are the three largest countries in the world by area? List them with approximate sizes."
            val p2 = "인공지능이 인류에게 미치는 긍정적 영향 3가지를 설명해주세요."
            val isP1 = prompt == p1
            val isP2 = prompt == p2
            Button(
                onClick = { prompt = p1 },
                colors = if (isP1) ButtonDefaults.buttonColors()
                    else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.weight(1f)
            ) { Text("P1: 영어") }
            Button(
                onClick = { prompt = p2 },
                colors = if (isP2) ButtonDefaults.buttonColors()
                    else ButtonDefaults.outlinedButtonColors(),
                modifier = Modifier.weight(1f)
            ) { Text("P2: 한국어") }
        }

        // 프롬프트 입력 (여러 줄, 읽기 전용으로 표시)
        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it },
            label = { Text("프롬프트") },
            readOnly = true,
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth()
        )

        // 최대 토큰 수 (벤치마크용 256 고정)
        OutlinedTextField(
            value = maxTokens,
            onValueChange = { maxTokens = it },
            label = { Text("최대 토큰 수") },
            readOnly = true,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            modifier = Modifier.fillMaxWidth()
        )

        // 버튼 Row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = {
                    val job = scope.launch {
                        try {
                            isLoading = true
                            status = "모델 로딩 중..."
                            response = ""
                            perfInfo = PerfInfo()

                            val modelFile = ModelDownloader.getModelFile(context, selectedModel)
                            val loaded = withContext(Dispatchers.IO) {
                                engine.loadModel(modelFile.absolutePath)
                            }

                            if (loaded) {
                                status = "생성 중..."
                                isGenerating = true

                                val result = withContext(Dispatchers.IO) {
                                    engine.generate(prompt, maxTokens.toIntOrNull() ?: 256)
                                }
                                response = result

                                perfInfo = engine.getPerf()
                                status = "완료"
                                isGenerating = false
                            } else {
                                status = "오류: 모델 로딩 실패"
                            }
                        } catch (e: Exception) {
                            status = "오류: ${e.message ?: "알 수 없는 오류"}"
                            response = "[생성 중 오류 발생]\n${e.message}"
                            isGenerating = false
                        } finally {
                            isLoading = false
                        }
                    }
                    generateJob = job
                },
                enabled = !isLoading && !isGenerating && isDownloaded,
                modifier = Modifier.weight(1f)
            ) {
                Text("Generate")
            }

            Spacer(modifier = Modifier.width(8.dp))

            Button(
                onClick = {
                    engine.stop()
                    isGenerating = false
                    isLoading = false
                    status = "중지됨"
                    generateJob?.cancel()
                },
                enabled = isGenerating,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error
                ),
                modifier = Modifier.weight(1f)
            ) {
                Text("Stop")
            }
        }

        // 상태 표시
        Text(
            text = "상태: $status",
            style = MaterialTheme.typography.bodyLarge,
            color = when {
                status.startsWith("오류") -> MaterialTheme.colorScheme.error
                status == "완료" -> MaterialTheme.colorScheme.primary
                status == "생성 중..." -> MaterialTheme.colorScheme.tertiary
                else -> MaterialTheme.colorScheme.onSurface
            }
        )

        // 성능 지표
        if (perfInfo.tgTokPerSec > 0) {
            HorizontalDivider()
            Text(
                text = "성능 지표",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                "프리필: ${"%.1f".format(perfInfo.ppTokPerSec)} tok/s | " +
                    "생성: ${"%.1f".format(perfInfo.tgTokPerSec)} tok/s"
            )
            Text(
                "프롬프트: ${perfInfo.nPromptTokens} tokens | " +
                    "생성: ${perfInfo.nGeneratedTokens} tokens"
            )
            Text("로딩 시간: ${perfInfo.loadTimeMs}ms")
        }

        // 응답 텍스트
        if (response.isNotEmpty()) {
            HorizontalDivider()
            Text(
                text = "응답",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = response,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        // 하단 여백
        Spacer(modifier = Modifier.height(32.dp))
    }
}
