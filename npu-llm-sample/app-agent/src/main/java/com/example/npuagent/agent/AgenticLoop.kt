package com.example.npuagent.agent

import com.example.npullmengine.AppLogger as Log
import com.example.npuagent.engine.GenerateConfig
import com.example.npuagent.engine.LlmEngine
import com.example.npuagent.memory.MemoryManager
import kotlinx.coroutines.withTimeout

class AgenticLoop(
    private val engine: LlmEngine,
    private val toolRouter: ToolRouter,
    private val memory: MemoryManager,
    private val chatConfig: GenerateConfig = GenerateConfig.CHAT,
    private val toolConfig: GenerateConfig = GenerateConfig.TOOL_CALLING
) {
    companion object {
        private const val TAG = "AgenticLoop"
        const val MAX_TURNS = 5
        const val MAX_TOOL_CALLS = 10
        const val TOTAL_TIMEOUT_MS = 120_000L
        private const val MAX_TOOL_OUTPUT_CHARS = 2000
    }

    data class LoopResult(
        val response: String,
        val toolCallsMade: Int,
        val turns: Int
    )

    suspend fun run(
        userMessage: String? = null,
        isHeartbeat: Boolean = false
    ): LoopResult = try { withTimeout(TOTAL_TIMEOUT_MS) {
        Log.i(TAG, "run() userMessage=${userMessage?.take(50)}, isHeartbeat=$isHeartbeat")
        val systemPrompt = buildSystemPrompt(isHeartbeat)
        val conversationHistory = mutableListOf<Pair<String, String>>()  // role, content

        // Add context from memory
        val context = memory.buildContextBlock()
        if (context.isNotBlank()) {
            conversationHistory.add("system" to context)
        }

        // Add user message or heartbeat prompt
        if (userMessage != null) {
            conversationHistory.add("user" to userMessage)
            memory.onChatMessage("user", userMessage)
        } else if (isHeartbeat) {
            conversationHistory.add("system" to buildHeartbeatPrompt())
        }

        var turns = 0
        var totalToolCalls = 0
        var finalResponse = ""
        var consecutiveParseErrors = 0

        while (turns < MAX_TURNS && totalToolCalls < MAX_TOOL_CALLS) {
            turns++

            // Build full prompt
            val fullPrompt = buildPrompt(systemPrompt, conversationHistory)

            // Choose config based on whether we expect tool calls
            val config = if (turns == 1 && !isHeartbeat) chatConfig else toolConfig

            // Call LLM
            Log.i(TAG, "Turn $turns: calling LLM (${fullPrompt.length} chars)")
            val llmOutput = engine.generate(fullPrompt, config)
            Log.i(TAG, "Turn $turns: LLM output (${llmOutput.length} chars)")

            if (llmOutput.isBlank() || llmOutput.startsWith("[오류")) {
                finalResponse = llmOutput
                break
            }

            // Parse output
            val (textResponse, toolCall) = ToolCallParser.parse(llmOutput)

            if (ToolCallParser.isNoAction(llmOutput)) {
                Log.i(TAG, "Turn $turns: NO_ACTION")
                finalResponse = ""
                break
            }

            if (textResponse != null && toolCall == null) {
                // Pure text response - loop ends
                finalResponse = textResponse
                if (!isHeartbeat) {
                    memory.onChatMessage("assistant", textResponse)
                }
                break
            }

            if (toolCall != null) {
                consecutiveParseErrors = 0
                totalToolCalls++

                Log.i(TAG, "Turn $turns: tool_call=${toolCall.name}")

                // Execute tool
                val result = toolRouter.execute(toolCall)
                memory.onToolResult(toolCall.name, result.output)

                // Truncate large tool output to stay within token budget
                val truncatedOutput = if (result.output.length > MAX_TOOL_OUTPUT_CHARS) {
                    val keep = MAX_TOOL_OUTPUT_CHARS / 2
                    result.output.take(keep) +
                        "\n...[${result.output.length - MAX_TOOL_OUTPUT_CHARS} chars truncated]...\n" +
                        result.output.takeLast(keep)
                } else {
                    result.output
                }

                // Add to conversation for next turn
                conversationHistory.add("assistant" to llmOutput)
                conversationHistory.add("tool" to "[도구 결과: ${toolCall.name}]\n$truncatedOutput")

                Log.i(TAG, "Turn $turns: tool result success=${result.success} (${result.output.length} chars)")
            } else {
                // Parse error
                consecutiveParseErrors++
                Log.w(TAG, "Parse error #$consecutiveParseErrors: ${llmOutput.take(200)}")
                if (consecutiveParseErrors >= 2) {
                    finalResponse = llmOutput  // Give up parsing, return raw output
                    break
                }
                val feedback = ToolCallParser.buildParseErrorFeedback(llmOutput, "도구 호출 형식 오류")
                conversationHistory.add("system" to feedback)
            }
        }

        if (turns >= MAX_TURNS || totalToolCalls >= MAX_TOOL_CALLS) {
            Log.w(TAG, "Loop limit reached: turns=$turns, toolCalls=$totalToolCalls")
        }

        if (isHeartbeat && finalResponse.isNotBlank()) {
            memory.onHeartbeatResult("heartbeat_response", finalResponse.take(200))
        }

        Log.i(TAG, "Loop result: response=${finalResponse.take(100)}, turns=$turns, tools=$totalToolCalls")
        LoopResult(finalResponse, totalToolCalls, turns)
    } } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        Log.e(TAG, "Agentic loop timed out after ${TOTAL_TIMEOUT_MS}ms")
        throw e
    }

    private fun buildSystemPrompt(isHeartbeat: Boolean): String = buildString {
        append(memory.buildSystemPrompt())
        appendLine()
        append(toolRouter.getToolDefinitions())
        if (isHeartbeat) {
            appendLine()
            appendLine("## 하트비트 모드")
            appendLine("현재 하트비트 시간입니다. 메모리와 할 일을 점검하고, 필요한 행동을 수행하세요.")
            appendLine("행동이 필요 없으면 NO_ACTION을 출력하세요.")
        }
    }

    private fun buildHeartbeatPrompt(): String = buildString {
        appendLine("하트비트 점검 시간입니다.")
        appendLine("1. 할 일 목록에서 지금 해야 할 것이 있는가?")
        appendLine("2. 사용자에게 알려야 할 것이 있는가?")
        appendLine("3. 새로 학습한 패턴이 있는가?")
        appendLine("행동이 필요 없으면 NO_ACTION을 출력하세요.")
    }

    private fun buildPrompt(systemPrompt: String, history: List<Pair<String, String>>): String {
        val MAX_PROMPT_CHARS = 9000  // ~3000 tokens (chars/3 approximation for n_ctx=4096)

        // Always include system prompt block
        val systemBlock = buildString {
            appendLine("<|im_start|>system")
            appendLine(systemPrompt)
            appendLine("<|im_end|>")
        }

        val assistantSuffix = "<|im_start|>assistant"

        // Format a single history entry as a ChatML block
        fun formatBlock(role: String, content: String): String = buildString {
            when (role) {
                "system" -> {
                    appendLine("<|im_start|>system")
                    appendLine(content)
                    appendLine("<|im_end|>")
                }
                "user" -> {
                    appendLine("<|im_start|>user")
                    appendLine(content)
                    appendLine("<|im_end|>")
                }
                "assistant" -> {
                    appendLine("<|im_start|>assistant")
                    appendLine(content)
                    appendLine("<|im_end|>")
                }
                "tool" -> {
                    appendLine("<|im_start|>user")
                    appendLine("<tool_response>")
                    appendLine(content)
                    appendLine("</tool_response>")
                    appendLine("<|im_end|>")
                }
            }
        }

        // Build history from newest to oldest, stop when budget exceeded
        val historyBlocks = mutableListOf<String>()
        var totalChars = systemBlock.length + assistantSuffix.length

        for (i in history.indices.reversed()) {
            val (role, content) = history[i]
            val block = formatBlock(role, content)
            if (totalChars + block.length > MAX_PROMPT_CHARS && historyBlocks.isNotEmpty()) {
                Log.w(TAG, "buildPrompt: sliding window trimmed ${i + 1} oldest entries")
                break  // Budget exceeded, stop adding older history
            }
            historyBlocks.add(0, block)  // prepend to maintain chronological order
            totalChars += block.length
        }

        return buildString {
            append(systemBlock)
            historyBlocks.forEach { append(it) }
            // Open assistant turn for model to generate into
            append(assistantSuffix)
        }
    }
}
