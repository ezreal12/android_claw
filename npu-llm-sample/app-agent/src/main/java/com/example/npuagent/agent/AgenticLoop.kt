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
    private val agentConfig: GenerateConfig = GenerateConfig.AGENT,
    private val timeoutMs: Long = 900_000L,
    private val onStatus: ((String) -> Unit)? = null
) {
    companion object {
        private const val TAG = "AgenticLoop"
        const val MAX_TURNS = 5
        const val MAX_TOOL_CALLS = 10
        private const val MAX_TOOL_OUTPUT_CHARS = 2000

        // JSON 공통 규칙
        private const val JSON_RULES = """
arguments   ::= "{" ws members ws "}"
members     ::= pair ( "," ws pair )*
pair        ::= ws "\"" chars "\"" ws ":" ws value
value       ::= string | number | "true" | "false" | "null" | object | array
string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^"\\] | "\\" escape
escape      ::= ["\\nrt/]
number      ::= "-"? [0-9]+ ( "." [0-9]+ )?
object      ::= "{" ws ( members )? ws "}"
array       ::= "[" ws ( value ( "," ws value )* )? ws "]"
ws          ::= [ \t\n]*
"""

        /** Phase 1: 액션 도구만 허용 (notify_user 제외) + NO_ACTION */
        private const val ACTION_GRAMMAR = """
root        ::= tool-call | no-action
tool-call   ::= "<tool_call>\n" tool-json "\n</tool_call>"
no-action   ::= "NO_ACTION"
tool-json   ::= "{\"name\": \"" action-name "\", \"arguments\": " arguments "}"
action-name ::= "shell" | "shell_bg" | "shell_check" | "shell_kill" | "file_read" | "file_write" | "memory_read" | "memory_update" | "task_add" | "task_complete"
""" + JSON_RULES

        /** Phase 2: 결과 보고만 허용 (notify_user 강제) */
        private const val REPORT_GRAMMAR = """
root        ::= "<tool_call>\n" tool-json "\n</tool_call>"
tool-json   ::= "{\"name\": \"notify_user\", \"arguments\": " arguments "}"
""" + JSON_RULES
    }

    data class LoopResult(
        val response: String,
        val toolCallsMade: Int,
        val turns: Int
    )

    suspend fun run(
        userMessage: String? = null,
        isHeartbeat: Boolean = false
    ): LoopResult = try { withTimeout(timeoutMs) {
        val loopStartTime = System.currentTimeMillis()
        Log.i(TAG, "run() userMessage=${userMessage?.take(50)}, isHeartbeat=$isHeartbeat")
        Log.i(TAG, "Loop started: timeout=${timeoutMs}ms, maxTurns=$MAX_TURNS, maxTools=$MAX_TOOL_CALLS")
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

            // Select grammar: ACTION phase (before tool result) or REPORT phase (after tool result)
            val grammar = if (totalToolCalls == 0) ACTION_GRAMMAR.trim() else REPORT_GRAMMAR.trim()
            val phase = if (totalToolCalls == 0) "ACTION" else "REPORT"

            val statusMsg = if (totalToolCalls == 0)
                "🤔 Turn $turns: 도구 선택 중... (${fullPrompt.length / 3}토큰 처리)"
            else
                "📝 Turn $turns: 결과 정리 중... (${fullPrompt.length / 3}토큰 처리)"
            onStatus?.invoke(statusMsg)
            Log.i(TAG, "Turn $turns: calling LLM (${fullPrompt.length} chars, phase=$phase)")
            val llmStartTime = System.currentTimeMillis()
            val llmOutput = engine.generate(fullPrompt, agentConfig, grammar)
            val llmDuration = System.currentTimeMillis() - llmStartTime
            Log.i(TAG, "Turn $turns: LLM returned ${llmOutput.length} chars in ${llmDuration}ms")
            Log.i(TAG, "Turn $turns: LLM raw output: ${llmOutput.take(500)}")

            if (llmOutput.isBlank()) {
                Log.e(TAG, "Turn $turns: LLM returned blank output (prompt ${fullPrompt.length} chars)")
                onStatus?.invoke("❌ 응답 생성 실패: 컨텍스트 윈도우가 부족하거나 모델 오류가 발생했습니다.")
                finalResponse = "[오류: 응답 생성 실패 - 프롬프트(${fullPrompt.length / 3}토큰)가 컨텍스트 윈도우를 초과했을 수 있습니다. Settings에서 n_ctx를 높이세요.]"
                break
            }
            if (llmOutput.startsWith("[오류")) {
                onStatus?.invoke("❌ $llmOutput")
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
                // 도구 미사용 텍스트 응답 → 파싱 에러와 동일하게 재시도 유도
                consecutiveParseErrors++
                Log.w(TAG, "Turn $turns: text-only response, retry #$consecutiveParseErrors")
                if (consecutiveParseErrors >= 2) {
                    // 2번 연속 텍스트 → 수락하고 종료
                    finalResponse = textResponse
                    if (!isHeartbeat) memory.onChatMessage("assistant", textResponse)
                    break
                }
                onStatus?.invoke("🔄 도구를 사용하여 재시도합니다...")
                conversationHistory.add("assistant" to textResponse)
                conversationHistory.add("system" to
                    "[시스템] 반드시 도구를 사용하세요. 사용자에게 메시지를 전달할 때는 notify_user 도구를 사용하세요.")
                continue
            }

            if (toolCall != null) {
                consecutiveParseErrors = 0
                totalToolCalls++

                Log.i(TAG, "Turn $turns: tool_call=${toolCall.name}")
                onStatus?.invoke("🔧 도구 실행 중: ${toolCall.name}")

                // Execute tool
                val result = toolRouter.execute(toolCall)
                memory.onToolResult(toolCall.name, result.output)

                // notify_user is the final response — break immediately
                if (toolCall.name == "notify_user") {
                    finalResponse = toolCall.arguments.optString("message", result.output)
                    if (!isHeartbeat) memory.onChatMessage("assistant", finalResponse)
                    Log.i(TAG, "Turn $turns: notify_user → loop done")
                    break
                }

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
                Log.i(TAG, "Turn $turns: tool result → LLM: ${truncatedOutput.take(300)}")
            } else {
                // Parse error
                consecutiveParseErrors++
                Log.w(TAG, "Parse error #$consecutiveParseErrors: ${llmOutput.take(200)}")
                if (consecutiveParseErrors >= 2) {
                    finalResponse = llmOutput  // Give up parsing, return raw output
                    break
                }
                onStatus?.invoke("🔄 응답 형식 오류, 재시도합니다...")
                val feedback = ToolCallParser.buildParseErrorFeedback(llmOutput, "도구 호출 형식 오류")
                conversationHistory.add("system" to feedback)
            }
        }

        if (turns >= MAX_TURNS || totalToolCalls >= MAX_TOOL_CALLS) {
            Log.w(TAG, "Loop limit reached: turns=$turns, toolCalls=$totalToolCalls")
            onStatus?.invoke("⚠️ 최대 시도 횟수에 도달했습니다.")
        }

        if (isHeartbeat && finalResponse.isNotBlank()) {
            memory.onHeartbeatResult("heartbeat_response", finalResponse.take(200))
        }

        val totalDuration = System.currentTimeMillis() - loopStartTime
        Log.i(TAG, "Loop done: total=${totalDuration}ms, turns=$turns, tools=$totalToolCalls")
        LoopResult(finalResponse, totalToolCalls, turns)
    } } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        Log.e(TAG, "Agentic loop timed out after ${timeoutMs}ms")
        onStatus?.invoke("⚠️ 응답 시간이 초과되었습니다.")
        LoopResult("[오류: 시간 초과]", 0, 0)
    }

    private fun buildSystemPrompt(isHeartbeat: Boolean): String = buildString {
        append(memory.buildSystemPrompt())
        appendLine()
        appendLine("## 필수 규칙")
        appendLine("모든 응답은 반드시 <tool_call> 형식의 도구 호출로 수행하세요.")
        appendLine("사용자에게 말할 때는 notify_user 도구를 사용하세요.")
        appendLine()
        append(toolRouter.getToolDefinitions())
        appendLine()
        appendLine("## 예시")
        appendLine("사용자: 홈 디렉토리가 어디야?")
        appendLine("어시스턴트:")
        appendLine("<tool_call>")
        appendLine("""{"name": "shell", "arguments": {"command": "pwd"}}""")
        appendLine("</tool_call>")
        if (isHeartbeat) {
            appendLine()
            appendLine("## 하트비트 모드")
            appendLine("메모리와 할 일을 점검하세요. 행동이 필요 없으면 NO_ACTION을 출력하세요.")
        }
    }

    private fun buildHeartbeatPrompt(): String = buildString {
        appendLine("하트비트 점검: 할 일 목록과 메모리를 확인하세요.")
        appendLine("행동이 필요 없으면 NO_ACTION을 출력하세요.")
    }

    private fun buildPrompt(systemPrompt: String, history: List<Pair<String, String>>): String {
        val MAX_PROMPT_CHARS = 6000  // ~2000 tokens for n_ctx=2048 compatibility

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
