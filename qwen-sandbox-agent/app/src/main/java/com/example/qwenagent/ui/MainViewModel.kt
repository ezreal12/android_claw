package com.example.qwenagent.ui

import android.app.Application
import com.example.qwenagent.util.AppLog as Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.qwenagent.agent.AgentEvent
import com.example.qwenagent.agent.PlanExecuteLoop
import com.example.qwenagent.agent.ToolRouter
import com.example.qwenagent.engine.LlmEngine
import com.example.qwenagent.engine.ModelConfig
import com.example.qwenagent.sandbox.SandboxManager
import com.example.qwenagent.tools.FileInfoTool
import com.example.qwenagent.tools.FileReadTool
import com.example.qwenagent.tools.FileWriteTool
import com.example.qwenagent.tools.GrepTool
import com.example.qwenagent.tools.ShellTool
import com.example.qwenagent.tools.WatchNotifyTool
import com.example.qwenagent.watch.AgentEmotionMapper
import com.example.qwenagent.watch.WatchConnectionManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

// ---- 데이터 모델 ----

data class ChatMessage(
    val role: String,      // "user" | "assistant" | "system" | "error"
    val content: String,
    val timestamp: Long = System.currentTimeMillis()
)

data class StepProgress(
    val currentStep: Int,
    val totalSteps: Int,
    val currentTask: String
)

/**
 * UI와 에이전트 시스템의 연결점.
 *
 * 채팅 메시지 상태, 모델 로딩, 에이전트 실행을 관리한다.
 * PlanExecuteLoop의 Flow<AgentEvent>를 수집하여 실시간 UI 업데이트를 제공한다.
 */
class MainViewModel(application: Application) : AndroidViewModel(application) {

    companion object {
        private const val TAG = "MainViewModel"
        private const val DEFAULT_MODEL_PATH =
            "/data/local/tmp/models/qwen3-4b-instruct-2507-q4_0.gguf"

        /**
         * 모델 파일 후보 경로. 앞에서부터 존재 여부를 확인한다.
         * - qwen3-4b-instruct-2507-q4_0.gguf : Qwen3-4B-Instruct-2507 Q4_0 (권장)
         * - qwen3-4b-q4_0.gguf              : Qwen3-4B Q4_0 (폴백)
         * 두 파일 모두 ggml-hexagon NPU 호환 아키텍처(qwen3) + Q4_0 양자화다.
         */
        private val MODEL_PATH_CANDIDATES = listOf(
            DEFAULT_MODEL_PATH,
            "/data/local/tmp/models/qwen3-4b-q4_0.gguf"
        )
    }

    // ---- UI 상태 ----

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _isProcessing = MutableStateFlow(false)
    val isProcessing: StateFlow<Boolean> = _isProcessing.asStateFlow()

    private val _currentStep = MutableStateFlow<StepProgress?>(null)
    val currentStep: StateFlow<StepProgress?> = _currentStep.asStateFlow()

    private val _modelLoaded = MutableStateFlow(false)
    val modelLoaded: StateFlow<Boolean> = _modelLoaded.asStateFlow()

    private val _watchConnected = MutableStateFlow(false)
    val watchConnected: StateFlow<Boolean> = _watchConnected.asStateFlow()

    // ---- 에이전트 구성 요소 ----

    private val engine = LlmEngine()
    private lateinit var sandboxManager: SandboxManager
    private lateinit var toolRouter: ToolRouter
    private lateinit var agentLoop: PlanExecuteLoop
    private lateinit var watchConnection: WatchConnectionManager

    private var currentJob: Job? = null

    // ---- 초기화 ----
    /**
     * 실제로 존재하는 모델 파일 경로를 찾는다.
     * 요청 경로가 없으면 후보 목록을 순서대로 확인한다.
     * 아무것도 없으면 요청 경로를 그대로 반환해 로드 실패 메시지를 보여준다.
     */
    private fun resolveModelPath(requested: String): String {
        if (File(requested).exists()) return requested
        for (candidate in MODEL_PATH_CANDIDATES) {
            if (File(candidate).exists()) {
                Log.i(TAG, "모델 경로 대체: $requested -> $candidate")
                return candidate
            }
        }
        return requested
    }

    /**
     * 에이전트 시스템을 초기화한다.
     *
     * 1. LlmEngine 로드
     * 2. SandboxManager 세션 생성
     * 3. 도구 등록
     * 4. PlanExecuteLoop 생성
     *
     * @param modelPath GGUF 모델 파일 경로. 기본값은 DEFAULT_MODEL_PATH.
     */
    fun initializeAgent(modelPath: String = DEFAULT_MODEL_PATH) {
        if (_isLoading.value || _modelLoaded.value) {
            Log.w(TAG, "이미 로딩 중이거나 로드 완료됨")
            return
        }

        viewModelScope.launch {
            _isLoading.value = true
            addSystemMessage("모델 로딩 중...")

            try {
                val context = getApplication<Application>()

                // 1. 모델 로드 (요청 경로가 없으면 존재하는 후보 경로로 대체)
                val resolvedModelPath = resolveModelPath(modelPath)
                Log.i(TAG, "모델 로드 시작: $resolvedModelPath")
                val loadSuccess = engine.loadModel(
                    context = context,
                    modelPath = resolvedModelPath,
                    config = ModelConfig()
                )

                if (!loadSuccess) {
                    addErrorMessage("모델 로드 실패: $modelPath")
                    _isLoading.value = false
                    return@launch
                }

                Log.i(TAG, "모델 로드 완료")

                // 2. 샌드박스 세션 생성
                sandboxManager = SandboxManager(context)
                sandboxManager.createSession(viewModelScope)
                Log.i(TAG, "샌드박스 세션 생성 완료")

                // 3. 도구 등록
                toolRouter = ToolRouter()
                toolRouter.registerTool(ShellTool(sandboxManager))
                toolRouter.registerTool(FileReadTool(sandboxManager))
                toolRouter.registerTool(FileWriteTool(sandboxManager))
                toolRouter.registerTool(FileInfoTool(sandboxManager))
                toolRouter.registerTool(GrepTool(sandboxManager))
                Log.i(TAG, "도구 등록 완료: ${toolRouter.toolCount()}개")

                // 4. 워치 연결 초기화
                watchConnection = WatchConnectionManager(context)
                watchConnection.initialize()
                toolRouter.registerTool(WatchNotifyTool(watchConnection))
                // 워치 연결 상태를 UI에 노출
                viewModelScope.launch {
                    watchConnection.isConnected.collect { connected ->
                        _watchConnected.value = connected
                    }
                }
                Log.i(TAG, "워치 연결 + watch_notify 도구 등록 완료")

                // 5. PlanExecuteLoop 생성 (워치 연결 전달)
                agentLoop = PlanExecuteLoop(engine, toolRouter, watchConnectionManager = watchConnection)
                Log.i(TAG, "에이전트 루프 생성 완료")

                _modelLoaded.value = true
                _isLoading.value = false
                addSystemMessage("에이전트 준비 완료")

            } catch (e: Exception) {
                Log.e(TAG, "초기화 실패", e)
                addErrorMessage("초기화 실패: ${e.message}")
                _isLoading.value = false
            }
        }
    }

    // ---- 메시지 전송 ----

    /**
     * 사용자 메시지를 에이전트에 전송하고 응답을 수집한다.
     *
     * PlanExecuteLoop.run()이 반환하는 Flow<AgentEvent>를 collect하여
     * 각 이벤트를 UI 상태에 반영한다.
     *
     * @param text 사용자 입력 텍스트
     */
    fun sendMessage(text: String) {
        if (text.isBlank()) return
        if (_isProcessing.value) {
            Log.w(TAG, "이미 처리 중")
            return
        }
        if (!_modelLoaded.value) {
            addErrorMessage("모델이 로드되지 않았습니다")
            return
        }

        // 사용자 메시지 추가
        addMessage(ChatMessage(role = "user", content = text))

        currentJob = viewModelScope.launch {
            _isProcessing.value = true
            _currentStep.value = null

            try {
                agentLoop.run(text).collect { event ->
                    handleAgentEvent(event)
                }
            } catch (e: Exception) {
                Log.e(TAG, "에이전트 실행 오류", e)
                addErrorMessage("실행 오류: ${e.message}")
            } finally {
                _isProcessing.value = false
                _currentStep.value = null
            }
        }
    }

    /**
     * AgentEvent를 처리하여 UI 상태를 업데이트하고,
     * 워치에 감정 변경 및 작업완료 알림을 전송한다.
     */
    private fun handleAgentEvent(event: AgentEvent) {
        // 워치 감정 매핑 및 전송
        if (::watchConnection.isInitialized) {
            val emotionPair = AgentEmotionMapper.map(event)
            if (emotionPair != null) {
                viewModelScope.launch {
                    watchConnection.sendEmotion(emotionPair.first, emotionPair.second)
                }
            }

            if (AgentEmotionMapper.shouldNotify(event)) {
                viewModelScope.launch {
                    val message = when (event) {
                        is AgentEvent.FinalResponse -> event.message.take(200)
                        is AgentEvent.Error -> "Error: ${event.message}".take(200)
                        else -> return@launch
                    }
                    val emotion = if (event is AgentEvent.FinalResponse &&
                        !AgentEmotionMapper.isErrorOutput(event.message)) "STAR" else "SAD"
                    watchConnection.sendTaskCompletion(emotion, message)
                }
            }
        }

        when (event) {
            is AgentEvent.PlanGenerated -> {
                val totalSteps = event.steps.size
                _currentStep.value = StepProgress(
                    currentStep = 0,
                    totalSteps = totalSteps,
                    currentTask = "계획 생성 완료 (${totalSteps}개 스텝)"
                )
                val planText = event.steps.joinToString("\n") { step ->
                    "${step.step}. ${step.task}"
                }
                addSystemMessage("계획:\n$planText")
                Log.i(TAG, "계획 생성: ${totalSteps}개 스텝")
            }

            is AgentEvent.StepStarted -> {
                val total = _currentStep.value?.totalSteps ?: event.index
                _currentStep.value = StepProgress(
                    currentStep = event.index,
                    totalSteps = total,
                    currentTask = event.task
                )
                addSystemMessage("스텝 ${event.index}: ${event.task}")
                Log.i(TAG, "스텝 시작: ${event.index} - ${event.task}")
            }

            is AgentEvent.ToolCalled -> {
                addSystemMessage("[도구] ${event.name}")
                Log.d(TAG, "도구 호출: ${event.name}")
            }

            is AgentEvent.ToolResultReceived -> {
                // 도구 결과는 상세 로그만 (UI 노이즈 최소화)
                Log.d(TAG, "도구 결과: ${event.output.take(200)}")
            }

            is AgentEvent.StepCompleted -> {
                val total = _currentStep.value?.totalSteps ?: event.index
                _currentStep.value = StepProgress(
                    currentStep = event.index,
                    totalSteps = total,
                    currentTask = "스텝 ${event.index} 완료"
                )
                Log.i(TAG, "스텝 완료: ${event.index} - ${event.summary}")
            }

            is AgentEvent.TokenGenerated -> {
                // 스트리밍 토큰은 현재 무시 (최종 응답에서 전체 수신)
                Log.v(TAG, "토큰: ${event.token}")
            }

            is AgentEvent.FinalResponse -> {
                addMessage(ChatMessage(role = "assistant", content = event.message))
                Log.i(TAG, "최종 응답: ${event.message}")
            }

            is AgentEvent.Error -> {
                addErrorMessage(event.message)
                Log.e(TAG, "에이전트 에러: ${event.message}")
            }
        }
    }

    // ---- 정지 / 해제 ----

    /**
     * 진행 중인 에이전트 작업을 중단한다.
     */
    fun stopAgent() {
        currentJob?.cancel()
        currentJob = null
        engine.stop()
        _isProcessing.value = false
        _currentStep.value = null
        addSystemMessage("작업이 중단되었습니다")
        Log.i(TAG, "에이전트 중단")
    }

    /**
     * 엔진과 샌드박스를 해제한다.
     * ViewModel이 파괴될 때 자동 호출된다.
     */
    override fun onCleared() {
        super.onCleared()
        currentJob?.cancel()
        engine.stop()
        engine.release()
        if (::sandboxManager.isInitialized) {
            sandboxManager.closeSession()
        }
        if (::watchConnection.isInitialized) {
            watchConnection.release()
        }
        Log.i(TAG, "ViewModel 해제")
    }

    // ---- 메시지 헬퍼 ----

    private fun addMessage(message: ChatMessage) {
        _messages.value = _messages.value + message
    }

    private fun addSystemMessage(content: String) {
        addMessage(ChatMessage(role = "system", content = content))
    }

    private fun addErrorMessage(content: String) {
        addMessage(ChatMessage(role = "error", content = content))
    }
}
