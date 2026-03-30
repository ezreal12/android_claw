# Model Selector & Download Feature Implementation Plan

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** NPU 호환 LLM 모델을 셀렉트 박스로 선택하고 HuggingFace에서 다운로드하여 실행할 수 있는 기능 구현

**Architecture:** ModelRegistry(모델 카탈로그) + ModelDownloader(HF 다운로드) + UI 셀렉트 박스. 모델 경로 직접 입력 대신 드롭다운에서 모델을 선택하면 자동 다운로드 후 로딩.

**Tech Stack:** Kotlin, Jetpack Compose (DropdownMenu), OkHttp (다운로드), coroutines

---

## Task 1: ModelInfo 데이터 클래스 + ModelRegistry

**Files:**
- Create: `app/src/main/java/com/example/npullm/ModelRegistry.kt`

모델 카탈로그를 정의하는 데이터 클래스와 레지스트리:

```kotlin
package com.example.npullm

data class ModelInfo(
    val id: String,
    val displayName: String,
    val parameterSize: String,
    val quantization: String,
    val fileSizeMb: Int,
    val downloadUrl: String,
    val fileName: String,
    val license: String,
    val description: String
)

object ModelRegistry {
    val models = listOf(
        ModelInfo(
            id = "qwen2.5-0.5b",
            displayName = "Qwen2.5 0.5B",
            parameterSize = "0.5B",
            quantization = "Q4_0",
            fileSizeMb = 350,
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-0.5B-Instruct-GGUF/resolve/main/Qwen2.5-0.5B-Instruct-Q4_0.gguf",
            fileName = "Qwen2.5-0.5B-Instruct-Q4_0.gguf",
            license = "Apache 2.0",
            description = "NPU 테스트용 초경량 모델"
        ),
        ModelInfo(
            id = "qwen2.5-1.5b",
            displayName = "Qwen2.5 1.5B",
            parameterSize = "1.5B",
            quantization = "Q4_0",
            fileSizeMb = 1000,
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-1.5B-Instruct-GGUF/resolve/main/Qwen2.5-1.5B-Instruct-Q4_0.gguf",
            fileName = "Qwen2.5-1.5B-Instruct-Q4_0.gguf",
            license = "Apache 2.0",
            description = "경량 다국어 (한국어 포함)"
        ),
        ModelInfo(
            id = "qwen2.5-3b",
            displayName = "Qwen2.5 3B (권장)",
            parameterSize = "3B",
            quantization = "Q4_0",
            fileSizeMb = 1820,
            downloadUrl = "https://huggingface.co/bartowski/Qwen2.5-3B-Instruct-GGUF/resolve/main/Qwen2.5-3B-Instruct-Q4_0.gguf",
            fileName = "Qwen2.5-3B-Instruct-Q4_0.gguf",
            license = "Apache 2.0",
            description = "NPU 최적 크기, 한국어 우수"
        ),
        ModelInfo(
            id = "llama-3.2-1b",
            displayName = "Llama 3.2 1B",
            parameterSize = "1B",
            quantization = "Q4_0",
            fileSizeMb = 770,
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-1B-Instruct-GGUF/resolve/main/Llama-3.2-1B-Instruct-Q4_0.gguf",
            fileName = "Llama-3.2-1B-Instruct-Q4_0.gguf",
            license = "Llama Community",
            description = "Meta 모바일 최적화, 128K 문맥"
        ),
        ModelInfo(
            id = "llama-3.2-3b",
            displayName = "Llama 3.2 3B",
            parameterSize = "3B",
            quantization = "Q4_0",
            fileSizeMb = 1920,
            downloadUrl = "https://huggingface.co/bartowski/Llama-3.2-3B-Instruct-GGUF/resolve/main/Llama-3.2-3B-Instruct-Q4_0.gguf",
            fileName = "Llama-3.2-3B-Instruct-Q4_0.gguf",
            license = "Llama Community",
            description = "Hexagon 기본 타겟 모델"
        ),
        ModelInfo(
            id = "phi-4-mini",
            displayName = "Phi-4 Mini 3.8B",
            parameterSize = "3.8B",
            quantization = "Q4_K_M",
            fileSizeMb = 2330,
            downloadUrl = "https://huggingface.co/unsloth/Phi-4-mini-instruct-GGUF/resolve/main/Phi-4-mini-instruct-Q4_K_M.gguf",
            fileName = "Phi-4-mini-instruct-Q4_K_M.gguf",
            license = "MIT",
            description = "추론/수학 강점, MIT 라이선스"
        ),
        ModelInfo(
            id = "gemma-3-1b",
            displayName = "Gemma 3 1B",
            parameterSize = "1B",
            quantization = "Q4_0",
            fileSizeMb = 600,
            downloadUrl = "https://huggingface.co/bartowski/google_gemma-3-1b-it-GGUF/resolve/main/google_gemma-3-1b-it-Q4_0.gguf",
            fileName = "google_gemma-3-1b-it-Q4_0.gguf",
            license = "Gemma ToU",
            description = "Google QAT 최적화"
        ),
        ModelInfo(
            id = "smollm2-1.7b",
            displayName = "SmolLM2 1.7B",
            parameterSize = "1.7B",
            quantization = "Q4_0",
            fileSizeMb = 1000,
            downloadUrl = "https://huggingface.co/bartowski/SmolLM2-1.7B-Instruct-GGUF/resolve/main/SmolLM2-1.7B-Instruct-Q4_0.gguf",
            fileName = "SmolLM2-1.7B-Instruct-Q4_0.gguf",
            license = "Apache 2.0",
            description = "HuggingFace 초경량 모델"
        ),
        ModelInfo(
            id = "yi-1.5-6b",
            displayName = "Yi-1.5 6B (최대)",
            parameterSize = "6B",
            quantization = "Q4_K_M",
            fileSizeMb = 3480,
            downloadUrl = "https://huggingface.co/bartowski/Yi-1.5-6B-Chat-GGUF/resolve/main/Yi-1.5-6B-Chat-Q4_K_M.gguf",
            fileName = "Yi-1.5-6B-Chat-Q4_K_M.gguf",
            license = "Apache 2.0",
            description = "NPU 완전 오프로드 가능 최대 모델"
        )
    )

    fun findById(id: String): ModelInfo? = models.find { it.id == id }
}
```

---

## Task 2: ModelDownloader (HuggingFace 다운로드)

**Files:**
- Create: `app/src/main/java/com/example/npullm/ModelDownloader.kt`

HuggingFace에서 GGUF 파일을 다운로드하는 클래스:

```kotlin
package com.example.npullm

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object ModelDownloader {

    fun getModelDir(context: Context): File {
        val dir = File(context.filesDir, "models")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun getModelFile(context: Context, model: ModelInfo): File {
        return File(getModelDir(context), model.fileName)
    }

    fun isDownloaded(context: Context, model: ModelInfo): Boolean {
        val file = getModelFile(context, model)
        return file.exists() && file.length() > 0
    }

    suspend fun download(
        context: Context,
        model: ModelInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            val file = getModelFile(context, model)
            if (file.exists() && file.length() > 0) {
                return@withContext Result.success(file)
            }

            val tempFile = File(file.parentFile, "${file.name}.tmp")
            val url = URL(model.downloadUrl)
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = true
            conn.connectTimeout = 30_000
            conn.readTimeout = 60_000

            val totalBytes = conn.contentLengthLong
            var downloadedBytes = 0L

            conn.inputStream.use { input ->
                tempFile.outputStream().use { output ->
                    val buffer = ByteArray(8192)
                    var read: Int
                    while (input.read(buffer).also { read = it } != -1) {
                        output.write(buffer, 0, read)
                        downloadedBytes += read
                        if (totalBytes > 0) {
                            onProgress(downloadedBytes.toFloat() / totalBytes)
                        }
                    }
                }
            }
            conn.disconnect()

            tempFile.renameTo(file)
            Result.success(file)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun deleteModel(context: Context, model: ModelInfo): Boolean {
        val file = getModelFile(context, model)
        return if (file.exists()) file.delete() else false
    }
}
```

---

## Task 3: UI 업데이트 - 모델 선택 드롭다운 + 다운로드 진행률

**Files:**
- Modify: `app/src/main/java/com/example/npullm/MainActivity.kt`

모델 경로 텍스트 입력을 **모델 선택 드롭다운**으로 교체:
- DropdownMenu로 ModelRegistry의 모델 목록 표시
- 각 모델의 다운로드 상태 표시 (다운로드됨/미다운로드)
- 다운로드 버튼 + 진행률 표시
- 모델 크기, 라이선스 정보 표시
- 다운로드 완료 후 자동으로 Generate 가능

핵심 UI 변경:
1. `OutlinedTextField(modelPath)` → `ExposedDropdownMenuBox` + `DropdownMenuItem` 목록
2. "다운로드" 버튼 추가 (미다운로드 모델 선택 시 표시)
3. `LinearProgressIndicator` (다운로드 진행률)
4. 모델 정보 텍스트 (크기, 라이선스)

---

## Task 4: build.gradle.kts 인터넷 권한 + AndroidManifest 업데이트

**Files:**
- Modify: `app/src/main/AndroidManifest.xml` - INTERNET 권한 추가
- Modify: `app/build.gradle.kts` - OkHttp 의존성 불필요 (HttpURLConnection 사용)

```xml
<uses-permission android:name="android.permission.INTERNET" />
```
