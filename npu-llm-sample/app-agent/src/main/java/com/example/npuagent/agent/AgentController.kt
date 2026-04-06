package com.example.npuagent.agent

import android.content.Context
import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.engine.GenerateConfig
import com.example.npuagent.engine.LlmEngine
import com.example.npuagent.engine.ModelConfig
import com.example.npuagent.engine.AgentModelRegistry
import com.example.npuagent.memory.MemoryManager
import com.example.npuagent.sandbox.CommandRegistry
import com.example.npuagent.sandbox.SandboxManager
import com.example.npuagent.agent.tools.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import java.io.File

enum class AgentState { IDLE, LOADING, THINKING, ACTING, HEARTBEAT, STOPPED }

class AgentController(private val context: Context) {
    companion object {
        private const val TAG = "AgentController"
        private const val HEARTBEAT_INTERVAL_MS = 180_000L  // 3분
    }

    val engine = LlmEngine()
    val memory = MemoryManager(context)
    val sandbox = SandboxManager(context)
    val commandRegistry = CommandRegistry()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _state = MutableStateFlow(AgentState.IDLE)
    val state: StateFlow<AgentState> = _state

    private val _chatMessages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val chatMessages: StateFlow<List<Pair<String, String>>> = _chatMessages

    private val _initialized = MutableStateFlow(false)

    private lateinit var toolRouter: ToolRouter
    private lateinit var agenticLoop: AgenticLoop

    var modelConfig = AgentModelRegistry.defaultModel.defaultModelConfig
    var modelTimeoutMs: Long = 900_000L  // MainViewModel에서 모델별 설정
    var generateConfig = GenerateConfig.CHAT  // Settings UI용 (에이전틱 루프와 무관)

    private var eventLoopJob: Job? = null

    suspend fun initialize(modelPath: String, config: ModelConfig = modelConfig) {
        Log.i(TAG, "Initializing agent: modelPath=$modelPath, config=$config, timeout=${modelTimeoutMs}ms")
        _state.value = AgentState.LOADING
        Log.d(TAG, "State: ${_state.value}")
        addChatMessage("status", "⏳ 모델을 로딩하고 있습니다...")
        modelConfig = config

        val loaded = engine.loadModel(context, modelPath, config)
        if (!loaded) {
            _state.value = AgentState.STOPPED
            Log.d(TAG, "State: ${_state.value}")
            Log.e(TAG, "Model loading failed: modelPath=$modelPath")
            addChatMessage("status", "❌ 모델 로딩에 실패했습니다.")
            throw RuntimeException("모델 로딩 실패")
        }

        // Initialize sandbox
        val session = sandbox.createSession(scope)

        // Build tools
        val filesDir = context.filesDir
        val tools = listOf(
            ShellTool(sandbox, commandRegistry),
            ShellBgTool(sandbox, commandRegistry),
            ShellCheckTool(sandbox, commandRegistry),
            ShellKillTool(sandbox, commandRegistry),
            FileReadTool(filesDir),
            FileWriteTool(filesDir),
            MemoryReadTool(memory),
            MemoryUpdateTool(memory),
            TaskAddTool(memory),
            TaskCompleteTool(memory),
            NotifyTool { msg -> addChatMessage("assistant", msg) }
        )
        toolRouter = ToolRouter(tools)
        agenticLoop = AgenticLoop(engine, toolRouter, memory, timeoutMs = modelTimeoutMs) { status ->
            addChatMessage("status", status)
        }

        _state.value = AgentState.IDLE
        Log.d(TAG, "State: ${_state.value}")
        _initialized.value = true
        startEventLoop()
        addChatMessage("status", "✅ 에이전트가 준비되었습니다.")
        Log.i(TAG, "Agent initialized, event loop started")
    }

    /**
     * Single event loop with idle timeout for heartbeat.
     * Sequential execution — no mutex needed, heartbeat can never overlap with user messages.
     */
    private fun startEventLoop() {
        eventLoopJob?.cancel()
        eventLoopJob = scope.launch {
            Log.i(TAG, "Event loop started")
            while (isActive) {
                // Wait for next event, or heartbeat on timeout
                val event = withTimeoutOrNull(HEARTBEAT_INTERVAL_MS) {
                    EventBus.events.first()
                }

                when (event) {
                    is AgentEvent.UserChat -> handleUserChat(event.message)
                    is AgentEvent.ShellOutput -> handleShellOutput(event.output)
                    is AgentEvent.Stop -> { stop(); break }
                    null -> handleHeartbeat()  // 3분 유휴 = 하트비트
                    else -> {}
                }
            }
        }
    }

    private suspend fun handleUserChat(message: String) {
        Log.d(TAG, "handleUserChat() called")
        _state.value = AgentState.THINKING
        Log.d(TAG, "State: ${_state.value}")
        addChatMessage("user", message)
        try {
            val result = agenticLoop.run(userMessage = message)
            // Note: notify_user tool already adds the message via NotifyTool callback.
            // Only add here if the loop ended without notify_user (e.g. text-only response).
            if (result.response.isNotBlank() && result.toolCallsMade == 0) {
                addChatMessage("assistant", result.response)
            }
        } catch (e: Exception) {
            addChatMessage("system", "⚠️ 오류: ${e.message}")
            Log.e(TAG, "Chat error", e)
        }
        _state.value = AgentState.IDLE
        Log.d(TAG, "State: ${_state.value}")
    }

    private suspend fun handleHeartbeat() {
        Log.d(TAG, "handleHeartbeat() called")
        _state.value = AgentState.HEARTBEAT
        Log.d(TAG, "State: ${_state.value}")
        try {
            val result = agenticLoop.run(isHeartbeat = true)
            if (result.response.isNotBlank()) {
                addChatMessage("system", "🤖 [자율 행동] ${result.response}")
            }
            Log.i(TAG, "Heartbeat: turns=${result.turns}, tools=${result.toolCallsMade}")
        } catch (e: Exception) {
            Log.e(TAG, "Heartbeat error", e)
        }
        _state.value = AgentState.IDLE
        Log.d(TAG, "State: ${_state.value}")
    }

    private suspend fun handleShellOutput(output: String) {
        Log.d(TAG, "handleShellOutput() called (${output.length} chars)")
        if (output.length > 10) {
            _state.value = AgentState.ACTING
            Log.d(TAG, "State: ${_state.value}")
            try {
                agenticLoop.run(userMessage = "셸 출력 발생:\n$output")
            } catch (e: Exception) {
                Log.e(TAG, "Shell output handling error", e)
            }
            _state.value = AgentState.IDLE
            Log.d(TAG, "State: ${_state.value}")
        }
    }

    private fun addChatMessage(role: String, content: String) {
        val current = _chatMessages.value.toMutableList()
        current.add(role to content)
        _chatMessages.value = current
    }

    fun sendMessage(message: String) {
        if (!_initialized.value) {
            Log.w(TAG, "sendMessage ignored - agent not initialized")
            addChatMessage("status", "⏳ 에이전트가 아직 준비되지 않았습니다. 잠시 후 다시 시도해주세요.")
            return
        }
        Log.d(TAG, "sendMessage: ${message.take(100)}")
        EventBus.tryEmit(AgentEvent.UserChat(message))
    }

    fun stop() {
        eventLoopJob?.cancel()
        eventLoopJob = null
        engine.stop()
        sandbox.closeSession()
        _initialized.value = false
        _state.value = AgentState.STOPPED
        Log.i(TAG, "Agent stopped")
    }

    fun release() {
        Log.i(TAG, "Agent released")
        stop()
        engine.release()
        scope.cancel()
    }
}
