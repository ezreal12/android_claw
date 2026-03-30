# NPU Agent App Implementation Plan

> **For Claude:** REQUIRED SUB-SKILL: Use superpowers:executing-plans to implement this plan task-by-task.

**Goal:** Galaxy S25 Ultra NPU에서 로컬 LLM(Qwen2.5 3B/Phi-4 Mini/Yi-1.5 6B)을 구동하여, proot Linux 샌드박스를 자율적으로 조작하는 AI 에이전트 Android 앱 개발

**Architecture:** NPU LLM Engine(llama.cpp+Hexagon) + 3계층 메모리(Core/Episodic/Procedural) + ReAct 에이전틱 루프 + proot Ubuntu 샌드박스 + Foreground Service 백그라운드 지속. JSON 설정 객체로 모든 하드코딩 제거.

**Tech Stack:** Kotlin, Jetpack Compose, C++/JNI (llama.cpp, forkpty), proot, SQLite, Kotlin Coroutines, Foreground Service

---

## Phase 1: 프로젝트 구조 생성 및 LLM 엔진 모듈 포크

### Task 1.1: 새 앱 모듈 디렉토리 생성

**Files:**
- Create: `app-agent/build.gradle.kts`
- Create: `app-agent/src/main/AndroidManifest.xml`
- Create: `app-agent/src/main/java/com/example/npuagent/`
- Modify: `settings.gradle.kts` (app-agent 모듈 추가)

**Step 1:** settings.gradle.kts에 `include(":app-agent")` 추가
**Step 2:** app-agent/build.gradle.kts 작성 (compileSdk=35, minSdk=28, arm64-v8a, Compose BOM)
**Step 3:** AndroidManifest.xml 작성 (INTERNET, FOREGROUND_SERVICE, WAKE_LOCK, REQUEST_IGNORE_BATTERY_OPTIMIZATIONS 퍼미션)
**Step 4:** 빌드 확인 `./gradlew :app-agent:assembleDebug`
**Step 5:** 커밋

---

### Task 1.2: LLM 엔진 C++ 하드코딩 제거 - ModelConfig JSON

**Files:**
- Modify: `app/src/main/cpp/llm_engine.h` (createContext 시그니처 확장)
- Modify: `app/src/main/cpp/llm_engine.cpp` (JSON 파싱으로 파라미터 수신)
- Modify: `app/src/main/cpp/llm_jni.cpp` (nativeLoadModel에 configJson 파라미터 추가)

**Step 1:** llm_engine.h에 `ModelConfig` 구조체 추가
```cpp
struct ModelConfig {
    int n_gpu_layers = 99;
    int n_ctx = 1024;
    int n_threads = 4;
    int n_batch = 512;
    bool flash_attn = true;
    std::string kv_cache_type = "q8_0";  // "f16", "q8_0", "q4_0"
};
```

**Step 2:** llm_engine.h의 loadModel/createContext를 ModelConfig 수신으로 변경
```cpp
bool loadModel(const std::string& model_path, const ModelConfig& config);
bool createContext(const ModelConfig& config);
```

**Step 3:** llm_engine.cpp 구현 변경 - 하드코딩 값을 config에서 읽도록
**Step 4:** llm_jni.cpp의 nativeLoadModel 시그니처 변경
```cpp
JNIEXPORT jlong JNICALL
Java_com_example_npuagent_LlmEngine_nativeLoadModel(
    JNIEnv* env, jobject thiz,
    jstring modelPath, jstring configJson);
```
**Step 5:** JSON 파싱 (org.json 또는 수동 파싱) 구현
**Step 6:** 빌드 확인
**Step 7:** 커밋

---

### Task 1.3: LLM 엔진 C++ 하드코딩 제거 - GenerateConfig JSON

**Files:**
- Modify: `app/src/main/cpp/llm_engine.h` (generate 시그니처 확장)
- Modify: `app/src/main/cpp/llm_engine.cpp` (샘플러 체인을 config 기반으로)
- Modify: `app/src/main/cpp/llm_jni.cpp` (nativeGenerate에 configJson 추가)

**Step 1:** llm_engine.h에 `GenerateConfig` 구조체 추가
```cpp
struct GenerateConfig {
    int max_tokens = 256;
    float temperature = 0.8f;
    int top_k = 40;
    float top_p = 0.9f;
    int seed = 42;
};
```

**Step 2:** generate() 시그니처 변경
```cpp
std::string generate(const std::string& prompt, const GenerateConfig& config,
                     std::function<bool(const std::string&)> token_callback = nullptr);
```

**Step 3:** 샘플러 체인 하드코딩 제거, config에서 읽도록 변경
**Step 4:** nativeGenerate JNI 시그니처 변경
```cpp
JNIEXPORT jstring JNICALL nativeGenerate(
    JNIEnv* env, jobject thiz,
    jlong enginePtr, jstring prompt, jstring generateConfigJson);
```
**Step 5:** 빌드 확인
**Step 6:** 커밋

---

### Task 1.4: Kotlin 래퍼 - ModelConfig/GenerateConfig 데이터 클래스

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/engine/ModelConfig.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/engine/GenerateConfig.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/engine/LlmEngine.kt`

**Step 1:** ModelConfig 데이터 클래스 작성 (toJson() 메서드 포함)
```kotlin
data class ModelConfig(
    val nGpuLayers: Int = 99,
    val nCtx: Int = 1024,
    val nThreads: Int = 4,
    val nBatch: Int = 512,
    val flashAttn: Boolean = true,
    val kvCacheType: String = "q8_0"
) {
    fun toJson(): String { /* JSONObject 직렬화 */ }
}
```

**Step 2:** GenerateConfig 데이터 클래스 작성
```kotlin
data class GenerateConfig(
    val maxTokens: Int = 256,
    val temperature: Float = 0.8f,
    val topK: Int = 40,
    val topP: Float = 0.9f,
    val seed: Int = 42
) {
    fun toJson(): String { /* JSONObject 직렬화 */ }
}
```

**Step 3:** LlmEngine.kt 래퍼 작성 (새 JNI 시그니처에 맞춰)
```kotlin
class LlmEngine {
    suspend fun loadModel(modelPath: String, config: ModelConfig): Boolean
    suspend fun generate(prompt: String, config: GenerateConfig): String
    fun stop()
    fun release()
    fun getPerf(): PerfInfo
}
```
**Step 4:** 커밋

---

### Task 1.5: 모델 레지스트리 (3개 모델만)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/engine/AgentModelRegistry.kt`

**Step 1:** 3개 모델만 포함하는 레지스트리 작성
```kotlin
object AgentModelRegistry {
    val models = listOf(
        ModelInfo("qwen2.5-3b", "Qwen2.5 3B", "3B", "Q4_0", 1820,
            downloadUrl, fileName, "Apache 2.0",
            "한국어 최우수, 속도/품질 균형 (기본값)",
            defaultModelConfig = ModelConfig(nCtx = 1024, nBatch = 512)),
        ModelInfo("phi-4-mini", "Phi-4 Mini 3.8B", "3.8B", "Q4_K_M", 2330,
            downloadUrl, fileName, "MIT",
            "추론/수학 최강, 영어 중심",
            defaultModelConfig = ModelConfig(nCtx = 1024, nBatch = 512)),
        ModelInfo("yi-1.5-6b", "Yi-1.5 6B", "6B", "Q4_K_M", 3480,
            downloadUrl, fileName, "Apache 2.0",
            "최고 품질, 메모리 최적화 적용",
            defaultModelConfig = ModelConfig(nCtx = 512, nBatch = 256))
    )
    val defaultModel = models[0]  // Qwen2.5 3B
}
```
**Step 2:** 커밋

---

## Phase 2: 메모리 시스템 구현

### Task 2.1: Core Memory (파일 기반)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/memory/CoreMemory.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/memory/CoreMemoryFiles.kt`

**Step 1:** CoreMemory 인터페이스 및 파일 구조 정의
```kotlin
class CoreMemory(private val baseDir: File) {
    // 파일: baseDir/core/IDENTITY.md, USER_PROFILE.md, TASK_QUEUE.json
    fun getIdentity(): String
    fun getUserProfile(): String
    fun getTaskQueue(): List<AgentTask>
    fun updateIdentity(content: String)
    fun updateUserProfile(content: String)
    fun addTask(task: AgentTask)
    fun completeTask(taskId: String)
    fun toPromptBlock(): String  // 시스템 프롬프트에 주입할 텍스트 (~1.5K tokens)
}

data class AgentTask(
    val id: String, val title: String, val status: String,
    val priority: Int, val createdAt: Long, val description: String
)
```
**Step 2:** 기본 IDENTITY.md, USER_PROFILE.md 템플릿 생성
**Step 3:** 커밋

---

### Task 2.2: Episodic Memory (SQLite)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/memory/EpisodicMemory.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/memory/EpisodicDbHelper.kt`

**Step 1:** SQLite 스키마 정의
```sql
CREATE TABLE episodes (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    timestamp INTEGER NOT NULL,
    type TEXT NOT NULL,        -- 'chat', 'heartbeat', 'tool_result', 'action'
    role TEXT NOT NULL,         -- 'user', 'assistant', 'system', 'tool'
    content TEXT NOT NULL,
    summary TEXT,               -- 압축된 요약
    metadata TEXT               -- JSON (tool_name, duration 등)
);
CREATE INDEX idx_episodes_time ON episodes(timestamp);
CREATE INDEX idx_episodes_type ON episodes(type);
```

**Step 2:** EpisodicMemory 클래스 구현
```kotlin
class EpisodicMemory(context: Context) {
    fun addEpisode(type: String, role: String, content: String, metadata: String? = null)
    fun getRecentEpisodes(limit: Int = 20): List<Episode>
    fun getEpisodesByType(type: String, limit: Int = 10): List<Episode>
    fun searchByKeyword(keyword: String): List<Episode>
    fun summarizeAndPrune(olderThanDays: Int = 7)
    fun toRecentContextBlock(maxTokens: Int = 2000): String
}
```
**Step 3:** 커밋

---

### Task 2.3: Procedural Memory (JSON)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/memory/ProceduralMemory.kt`

**Step 1:** 절차적 메모리 구현
```kotlin
class ProceduralMemory(private val baseDir: File) {
    // 파일: baseDir/procedural/procedures.json
    fun getProcedure(name: String): Procedure?
    fun saveProcedure(procedure: Procedure)
    fun recordSuccess(name: String)
    fun recordFailure(name: String, reason: String)
    fun getFrequentProcedures(limit: Int = 5): List<Procedure>
}

data class Procedure(
    val name: String, val steps: List<String>,
    val successCount: Int, val failureCount: Int,
    val lastFailureReason: String?, val learnedFix: String?,
    val confidence: Float
)
```
**Step 2:** 커밋

---

### Task 2.4: MemoryManager 통합

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/memory/MemoryManager.kt`

**Step 1:** 3계층 메모리를 통합하는 매니저 구현
```kotlin
class MemoryManager(context: Context) {
    val core: CoreMemory
    val episodic: EpisodicMemory
    val procedural: ProceduralMemory

    fun buildSystemPrompt(): String  // Core Memory → 시스템 프롬프트 조립
    fun buildContextBlock(): String  // 최근 에피소드 → 컨텍스트
    fun onHeartbeatResult(action: String, result: String)
    fun onChatMessage(role: String, content: String)
}
```
**Step 2:** 커밋

---

## Phase 3: Agent Runtime 구현

### Task 3.1: 도구 정의 및 ToolRouter

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/agent/Tool.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/agent/ToolRouter.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/agent/tools/ShellTool.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/agent/tools/FileTools.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/agent/tools/MemoryTools.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/agent/tools/TaskTools.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/agent/tools/NotifyTool.kt`

**Step 1:** Tool 인터페이스 및 결과 타입 정의
```kotlin
data class ToolCall(val name: String, val arguments: JSONObject)
data class ToolResult(val success: Boolean, val output: String)

interface Tool {
    val name: String
    val description: String
    val parameters: JSONObject  // JSON Schema
    suspend fun execute(args: JSONObject): ToolResult
}
```

**Step 2:** 각 도구 구현 (shell, file_read, file_write, memory_read, memory_update, task_add, task_complete, notify_user)
**Step 3:** ToolRouter 구현 (이름으로 도구 라우팅)
```kotlin
class ToolRouter(private val tools: Map<String, Tool>) {
    fun getToolDefinitions(): String  // LLM 프롬프트용 도구 설명 JSON
    suspend fun execute(toolCall: ToolCall): ToolResult
}
```
**Step 4:** 커밋

---

### Task 3.2: 도구 호출 파서 (LLM 출력 → ToolCall)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/agent/ToolCallParser.kt`

**Step 1:** LLM 텍스트 출력에서 도구 호출을 파싱
```kotlin
object ToolCallParser {
    // XML 태그 방식: <tool_call>{"name":"shell","arguments":{"command":"ls"}}</tool_call>
    fun parse(llmOutput: String): Pair<String?, ToolCall?>
    // 반환: (텍스트 응답, 도구 호출) - 둘 중 하나만 non-null
    fun isNoAction(llmOutput: String): Boolean  // "NO_ACTION" 감지
}
```

**Step 2:** JSON 파싱 실패 시 재시도 로직 (에러 메시지 포함 재생성)
**Step 3:** 커밋

---

### Task 3.3: AgenticLoop (ReAct 루프)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/agent/AgenticLoop.kt`

**Step 1:** ReAct 루프 구현
```kotlin
class AgenticLoop(
    private val engine: LlmEngine,
    private val toolRouter: ToolRouter,
    private val memory: MemoryManager,
    private val generateConfig: GenerateConfig
) {
    companion object {
        const val MAX_TURNS = 5
        const val MAX_TOOL_CALLS = 10
        const val TOOL_TIMEOUT_MS = 30_000L
        const val TOTAL_TIMEOUT_MS = 120_000L
    }

    suspend fun run(userMessage: String? = null, isHeartbeat: Boolean = false): String {
        // 1. 시스템 프롬프트 조립 (memory.buildSystemPrompt() + toolRouter.getToolDefinitions())
        // 2. 컨텍스트 조립 (memory.buildContextBlock() + userMessage)
        // 3. 루프:
        //    a. LLM 호출
        //    b. 파싱: 텍스트? → 반환, 도구 호출? → 실행 → 결과 피드백 → 반복
        //    c. MAX_TURNS/TOTAL_TIMEOUT 체크
        // 4. Episodic Memory에 기록
    }
}
```
**Step 2:** 도구 호출 시 temperature를 자동으로 낮추는 로직 (0.1)
**Step 3:** 커밋

---

### Task 3.4: EventBus 및 하트비트 스케줄러

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/agent/EventBus.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/agent/HeartbeatScheduler.kt`

**Step 1:** EventBus 구현 (SharedFlow 기반)
```kotlin
sealed class AgentEvent {
    data class UserChat(val message: String) : AgentEvent()
    data class ShellOutput(val output: String) : AgentEvent()
    data class ShellProcessExit(val exitCode: Int) : AgentEvent()
    data class FileChanged(val path: String) : AgentEvent()
    data class ScheduledTask(val taskId: String) : AgentEvent()
    object Heartbeat : AgentEvent()
}

object EventBus {
    private val _events = MutableSharedFlow<AgentEvent>()
    val events: SharedFlow<AgentEvent> = _events
    suspend fun emit(event: AgentEvent)
}
```

**Step 2:** HeartbeatScheduler 구현 (3분 주기)
```kotlin
class HeartbeatScheduler(private val scope: CoroutineScope) {
    private var job: Job? = null
    fun start(intervalMs: Long = 180_000L)  // 3분
    fun stop()
}
```
**Step 3:** 커밋

---

### Task 3.5: AgentService (이벤트 소비 + 루프 실행)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/agent/AgentService.kt`

**Step 1:** 이벤트를 수신하여 AgenticLoop를 실행하는 서비스
```kotlin
class AgentService {
    // EventBus를 구독하고, 이벤트에 따라 AgenticLoop.run() 호출
    // 사용자 채팅 → run(userMessage)
    // 하트비트 → run(isHeartbeat=true)
    // 셸 출력 → run("셸 출력 분석: $output")
    // 동시 실행 방지: Mutex로 직렬화
}
```
**Step 2:** 커밋

---

## Phase 4: Linux Sandbox 구현

### Task 4.1: JNI PTY 네이티브 코드

**Files:**
- Create: `app-agent/src/main/cpp/pty_jni.cpp`
- Modify: `app-agent/src/main/cpp/CMakeLists.txt`

**Step 1:** forkpty() 기반 PTY 생성 JNI 구현
```cpp
extern "C" JNIEXPORT jint JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeCreateSubprocess(
    JNIEnv* env, jobject thiz,
    jstring cmd, jstring workDir, jobjectArray envVars,
    jint rows, jint cols);
// 반환: PTY master fd

extern "C" JNIEXPORT void JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeResizeWindow(
    JNIEnv* env, jobject thiz, jint fd, jint rows, jint cols);

extern "C" JNIEXPORT void JNICALL
Java_com_example_npuagent_sandbox_PtyNative_nativeClose(
    JNIEnv* env, jobject thiz, jint fd);
```
**Step 2:** CMakeLists.txt에 pty_jni.cpp 추가
**Step 3:** 커밋

---

### Task 4.2: PTY 세션 매니저 (Kotlin)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/sandbox/PtyNative.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/sandbox/PtySession.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/sandbox/SandboxManager.kt`

**Step 1:** PtyNative JNI 바인딩 클래스
**Step 2:** PtySession (코루틴 기반 비동기 read/write)
```kotlin
class PtySession(private val fd: Int) {
    val outputFlow: SharedFlow<String>  // 셸 출력 스트림
    suspend fun write(command: String)  // 명령 전송
    fun resize(rows: Int, cols: Int)
    fun close()
}
```
**Step 3:** SandboxManager (proot 실행, rootfs 관리)
```kotlin
class SandboxManager(private val context: Context) {
    suspend fun setupRootfs(): Boolean   // Ubuntu rootfs 다운로드/설치
    fun isRootfsInstalled(): Boolean
    fun createSession(): PtySession     // proot로 Ubuntu 셸 시작
    fun getRootfsPath(): String
}
```
**Step 4:** 커밋

---

### Task 4.3: proot 바이너리 번들링 및 rootfs 설치

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/sandbox/RootfsInstaller.kt`
- Add: proot arm64 바이너리를 assets 또는 jniLibs에 포함

**Step 1:** proot 바이너리 NDK 크로스 컴파일 또는 사전 빌드 바이너리 사용
**Step 2:** Ubuntu minimal rootfs tarball 다운로드 로직 (~150MB)
**Step 3:** 앱 데이터 디렉토리에 추출하는 RootfsInstaller 구현
**Step 4:** proot 실행 명령 조립
```kotlin
fun buildProotCommand(): List<String> = listOf(
    "${filesDir}/bin/proot",
    "--rootfs=${filesDir}/ubuntu-rootfs",
    "--bind=/dev", "--bind=/proc", "--bind=/sys",
    "--root-id", "-w", "/root",
    "/bin/bash", "-l"
)
```
**Step 5:** 커밋

---

## Phase 5: UI 구현

### Task 5.1: 설정 화면 (고급 모드)

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/ui/SettingsScreen.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/ui/SettingsViewModel.kt`

**Step 1:** 모델 선택 UI (3개 라디오 카드: Qwen2.5 3B[기본], Phi-4 Mini, Yi-1.5 6B)
**Step 2:** ModelConfig 섹션 (n_ctx 프리셋 칩, n_threads 슬라이더, n_batch 프리셋 칩, flash_attn 토글, kv_cache_type 세그먼트)
**Step 3:** GenerateConfig 섹션 (max_tokens 슬라이더+입력, temperature 슬라이더, top_k 슬라이더, top_p 슬라이더, seed 숫자입력+랜덤 버튼)
**Step 4:** SharedPreferences로 설정 영속화
**Step 5:** 커밋

---

### Task 5.2: 채팅 UI

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/ui/ChatScreen.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/ui/ChatViewModel.kt`

**Step 1:** 메시지 목록 (LazyColumn), 입력 필드, 전송 버튼, STOP 버튼
**Step 2:** 에이전트 상태 표시 (idle/thinking/acting/heartbeat)
**Step 3:** 도구 호출 시각화 (셸 명령 실행 중 표시)
**Step 4:** 커밋

---

### Task 5.3: 터미널 UI

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/ui/TerminalScreen.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/ui/TerminalViewModel.kt`

**Step 1:** 모노스페이스 폰트, 출력 스크롤 (LazyColumn)
**Step 2:** PTY 출력 스트림 표시
**Step 3:** 사용자 직접 입력 지원 (선택적)
**Step 4:** 커밋

---

### Task 5.4: 메인 화면 네비게이션

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/ui/MainScreen.kt`
- Create: `app-agent/src/main/java/com/example/npuagent/MainActivity.kt`

**Step 1:** Bottom Navigation (Chat / Terminal / Settings 3탭)
**Step 2:** MainActivity에서 Compose 렌더링
**Step 3:** 커밋

---

## Phase 6: Foreground Service 및 백그라운드 지속

### Task 6.1: AgentForegroundService

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/service/AgentForegroundService.kt`

**Step 1:** Foreground Service 구현 (상시 알림 "AI 에이전트 동작 중")
**Step 2:** Partial Wake Lock (LLM 추론 중에만)
**Step 3:** 배터리 최적화 면제 요청 (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`)
**Step 4:** 서비스 내에서 AgentService, SandboxManager, LlmEngine 생명주기 관리
**Step 5:** STOP 버튼으로 서비스 종료
**Step 6:** 커밋

---

### Task 6.2: Application 클래스 및 초기화

**Files:**
- Create: `app-agent/src/main/java/com/example/npuagent/NpuAgentApplication.kt`

**Step 1:** NPU 초기화 (NpuInitializer)
**Step 2:** 서비스 시작
**Step 3:** 커밋

---

## Phase 7: 통합 테스트 및 디바이스 배포

### Task 7.1: 전체 빌드 및 설치

**Step 1:** `./gradlew :app-agent:assembleDebug`
**Step 2:** `adb install app-agent/build/outputs/apk/debug/app-agent-debug.apk`
**Step 3:** 실기기에서 모델 다운로드 → 설정 → 채팅 테스트
**Step 4:** 백그라운드 유지 테스트 (홈 버튼 → 3분 후 하트비트 확인)
**Step 5:** 커밋 (최종)

---

## 병렬 실행 가능 분석

| Phase | 의존성 | 병렬 가능 |
|-------|--------|----------|
| 1 (엔진 모듈) | 없음 | 독립 |
| 2 (메모리) | Phase 1 부분 의존 | 2.1~2.3 병렬 가능 |
| 3 (Agent Runtime) | Phase 1, 2 의존 | 3.1~3.2 병렬 가능 |
| 4 (Sandbox) | Phase 1 부분 의존 | **Phase 2, 3과 병렬 가능** |
| 5 (UI) | Phase 1~4 의존 | 5.1~5.3 병렬 가능 |
| 6 (Service) | Phase 3, 4 의존 | Phase 5와 병렬 가능 |
| 7 (통합) | 전체 의존 | 순차 |

### 최적 병렬 실행 순서
```
Round 1: Phase 1 (엔진 모듈 포크)
Round 2: Phase 2 (메모리) ∥ Phase 4 (Sandbox) -- 동시 실행
Round 3: Phase 3 (Agent Runtime) -- 메모리+엔진 완료 후
Round 4: Phase 5 (UI) ∥ Phase 6 (Service) -- 동시 실행
Round 5: Phase 7 (통합)
```
