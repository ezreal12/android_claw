package com.example.npuagent.agent

import android.content.Context
import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.engine.GenerateConfig
import com.example.npuagent.engine.LlmEngine
import com.example.npuagent.engine.ModelConfig
import com.example.npuagent.engine.AgentModelRegistry
import com.example.npuagent.memory.MemoryManager
import com.example.npuagent.sandbox.SandboxManager
import com.example.npuagent.agent.tools.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

enum class AgentState { IDLE, LOADING, THINKING, ACTING, HEARTBEAT, STOPPED }

class AgentController(private val context: Context) {
    companion object { private const val TAG = "AgentController" }

    val engine = LlmEngine()
    val memory = MemoryManager(context)
    val sandbox = SandboxManager(context)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val heartbeat = HeartbeatScheduler(scope)
    private val loopMutex = Mutex()

    private val _state = MutableStateFlow(AgentState.IDLE)
    val state: StateFlow<AgentState> = _state

    private val _chatMessages = MutableStateFlow<List<Pair<String, String>>>(emptyList())
    val chatMessages: StateFlow<List<Pair<String, String>>> = _chatMessages

    private lateinit var toolRouter: ToolRouter
    private lateinit var agenticLoop: AgenticLoop

    var modelConfig = AgentModelRegistry.defaultModel.defaultModelConfig
    var generateConfig = GenerateConfig.CHAT

    suspend fun initialize(modelPath: String, config: ModelConfig = modelConfig) {
        Log.i(TAG, "Initializing agent: modelPath=$modelPath, config=$config")
        _state.value = AgentState.LOADING
        Log.d(TAG, "State: ${_state.value}")
        modelConfig = config

        val loaded = engine.loadModel(context, modelPath, config)
        if (!loaded) {
            _state.value = AgentState.STOPPED
            Log.d(TAG, "State: ${_state.value}")
            Log.e(TAG, "Model loading failed: modelPath=$modelPath")
            throw RuntimeException("모델 로딩 실패")
        }

        // Initialize sandbox
        val session = sandbox.createSession(scope)

        // Build tools
        val filesDir = context.filesDir
        val tools = listOf(
            ShellTool(sandbox),
            FileReadTool(filesDir),
            FileWriteTool(filesDir),
            MemoryReadTool(memory),
            MemoryUpdateTool(memory),
            TaskAddTool(memory),
            TaskCompleteTool(memory),
            NotifyTool { msg -> addChatMessage("system", "🔔 $msg") }
        )
        toolRouter = ToolRouter(tools)
        agenticLoop = AgenticLoop(engine, toolRouter, memory, generateConfig)

        _state.value = AgentState.IDLE
        Log.d(TAG, "State: ${_state.value}")
        startEventLoop()
        heartbeat.start()
        Log.i(TAG, "Agent initialized, heartbeat started")
    }

    private fun startEventLoop() {
        Log.i(TAG, "Event loop started")
        scope.launch {
            EventBus.events.collect { event ->
                Log.d(TAG, "Handling event: ${event.javaClass.simpleName}")
                when (event) {
                    is AgentEvent.UserChat -> handleUserChat(event.message)
                    is AgentEvent.Heartbeat -> handleHeartbeat()
                    is AgentEvent.ShellOutput -> handleShellOutput(event.output)
                    is AgentEvent.Stop -> stop()
                    else -> {} // Other events
                }
            }
        }
    }

    private suspend fun handleUserChat(message: String) {
        Log.d(TAG, "handleUserChat() called")
        loopMutex.withLock {
            _state.value = AgentState.THINKING
            Log.d(TAG, "State: ${_state.value}")
            addChatMessage("user", message)
            try {
                val result = agenticLoop.run(userMessage = message)
                if (result.response.isNotBlank()) {
                    addChatMessage("assistant", result.response)
                }
            } catch (e: Exception) {
                addChatMessage("system", "오류: ${e.message}")
                Log.e(TAG, "Chat error", e)
            }
            _state.value = AgentState.IDLE
            Log.d(TAG, "State: ${_state.value}")
        }
    }

    private suspend fun handleHeartbeat() {
        if (loopMutex.isLocked) {
            Log.d(TAG, "Heartbeat skipped - mutex locked")
            return
        }
        Log.d(TAG, "handleHeartbeat() called")
        loopMutex.withLock {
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
    }

    private suspend fun handleShellOutput(output: String) {
        Log.d(TAG, "handleShellOutput() called (${output.length} chars)")
        // Only process significant output
        if (output.length > 10) {
            loopMutex.withLock {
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
    }

    private fun addChatMessage(role: String, content: String) {
        val current = _chatMessages.value.toMutableList()
        current.add(role to content)
        _chatMessages.value = current
    }

    fun sendMessage(message: String) {
        Log.d(TAG, "sendMessage: ${message.take(100)}")
        EventBus.tryEmit(AgentEvent.UserChat(message))
    }

    fun stop() {
        heartbeat.stop()
        engine.stop()
        sandbox.closeSession()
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
