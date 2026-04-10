package com.example.qwenagent.agent

import android.util.Log
import com.example.qwenagent.engine.GenerateConfig
import com.example.qwenagent.engine.LlmEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import com.example.qwenagent.watch.WatchConnectionManager
import org.json.JSONObject

/**
 * Plan-then-Execute 에이전트 루프.
 *
 * 동작 흐름:
 * 1. 사용자 메시지 수신 → 계획 추론 (PLAN_GRAMMAR)
 * 2. 각 스텝에 대해 미니 에이전틱 루프 (ACTION_GRAMMAR)
 * 3. 모든 스텝 완료 후 최종 응답 생성
 *
 * ContextManager는 별도 작업(#17)에서 구현하므로,
 * 여기서는 단순한 문자열 연결로 프롬프트를 빌드한다.
 *
 * @param engine LLM 엔진 인스턴스
 * @param toolRouter 도구 라우팅 인스턴스
 * @param contextManager 토큰 예산 관리 및 Observation Masking 담당
 */
class PlanExecuteLoop(
    private val engine: LlmEngine,
    private val toolRouter: ToolRouter,
    private val contextManager: ContextManager = ContextManager(),
    private val watchConnectionManager: WatchConnectionManager? = null
) {

    companion object {
        private const val TAG = "PlanExecuteLoop"

        /** 최대 스텝 수 */
        const val MAX_STEPS = 10

        /** 스텝 당 최대 LLM 호출 수 */
        const val MAX_STEP_ATTEMPTS = 8

        /** 전체 최대 LLM 호출 수 */
        const val MAX_TOTAL_CALLS = 30

        /** 파싱 실패 시 최대 재시도 횟수 */
        private const val MAX_PARSE_RETRIES = 3
    }

    /** 전체 LLM 호출 카운터 */
    private var totalLlmCalls = 0

    /**
     * 에이전트 루프를 실행한다.
     *
     * @param userMessage 사용자 입력 메시지
     * @return AgentEvent Flow (UI에서 collect하여 실시간 업데이트)
     */
    fun run(userMessage: String): Flow<AgentEvent> = flow {
        totalLlmCalls = 0

        // ── Phase 0: 환경 프리페치 ──────────────────────────────
        Log.i(TAG, "Phase 0: 환경 프리페치 시작")
        val envContext = fetchEnvironmentContext()
        Log.i(TAG, "환경 프리페치 완료: ${envContext.length}자")

        // ── Phase 1: 계획 추론 ──────────────────────────────────
        Log.i(TAG, "Phase 1: 계획 추론 시작")

        val planResult = generatePlan(userMessage, envContext)

        if (planResult is ToolCallParser.ParseError) {
            val errorMsg = "계획 생성 실패: ${planResult.reason}"
            Log.e(TAG, errorMsg)
            emit(AgentEvent.Error(errorMsg))
            return@flow
        }

        val steps = (planResult as ToolCallParser.PlanResult).steps
        Log.i(TAG, "계획 생성 완료: ${steps.size}개 스텝")
        emit(AgentEvent.PlanGenerated(steps))

        // ── Phase 2: 스텝별 실행 ────────────────────────────────
        Log.i(TAG, "Phase 2: 스텝 실행 시작")

        val stepSummaries = mutableListOf<String>()

        for ((index, step) in steps.withIndex()) {
            if (totalLlmCalls >= MAX_TOTAL_CALLS) {
                val msg = "전체 LLM 호출 한도 도달 ($MAX_TOTAL_CALLS)"
                Log.w(TAG, msg)
                emit(AgentEvent.Error(msg))
                break
            }

            emit(AgentEvent.StepStarted(index = index + 1, task = step.task))
            Log.i(TAG, "스텝 ${index + 1}/${steps.size} 시작: ${step.task}")

            val stepResult = executeStep(
                stepIndex = index + 1,
                task = step.task,
                allSteps = steps,
                previousSummaries = stepSummaries.toList(),
                eventEmitter = { emit(it) }
            )

            stepSummaries.add("Step ${index + 1}: ${stepResult.summary}")
            emit(AgentEvent.StepCompleted(index = index + 1, summary = stepResult.summary))
            Log.i(TAG, "스텝 ${index + 1} 완료: ${stepResult.summary}")
        }

        // ── Phase 3: 최종 응답 생성 ─────────────────────────────
        Log.i(TAG, "Phase 3: 최종 응답 생성")

        val finalResponse = generateFinalResponse(
            userMessage = userMessage,
            stepSummaries = stepSummaries
        ) { token ->
            emit(AgentEvent.TokenGenerated(token))
        }

        emit(AgentEvent.FinalResponse(finalResponse))
        Log.i(TAG, "에이전트 루프 완료 (총 LLM 호출: $totalLlmCalls)")
    }

    // ── 환경 프리페치 ─────────────────────────────────────────────

    /**
     * 계획 생성 전에 샌드박스 환경 정보를 수집한다.
     * pwd, ls, whoami를 실행하여 현재 작업 디렉토리와 파일 목록을 가져온다.
     * LLM 호출 없이 셸 명령 1회로 완료 (~50ms).
     */
    private suspend fun fetchEnvironmentContext(): String {
        val envOutput = try {
            val result = toolRouter.execute(
                name = "shell",
                arguments = JSONObject().put("command", "echo '=== PWD ===' && pwd && echo '=== FILES ===' && ls -la && echo '=== USER ===' && whoami")
            )
            if (result.success) {
                result.output
            } else {
                Log.w(TAG, "환경 프리페치 실패: ${result.output}")
                "Working directory: unknown\nFiles: unable to list"
            }
        } catch (e: Exception) {
            Log.e(TAG, "환경 프리페치 예외", e)
            "Working directory: unknown\nFiles: unable to list"
        }

        // 워치 센서 데이터 추가
        val sensorSummary = watchConnectionManager?.getLatestSensorSummary() ?: ""
        return if (sensorSummary.isNotEmpty()) {
            "$envOutput\n=== WATCH SENSORS ===\n$sensorSummary"
        } else {
            envOutput
        }
    }

    // ── 에러 복구 ────────────────────────────────────────────────

    /**
     * 도구 에러 발생 시 관련 경로를 자동 탐색하여 복구 정보를 제공한다.
     *
     * "No such file" 등의 경로 관련 에러가 발생하면:
     * 1. 에러 메시지에서 경로를 추출
     * 2. 해당 경로의 부모 디렉토리에 대해 ls 실행
     * 3. 결과를 원래 에러 메시지에 첨부하여 반환
     *
     * 이를 통해 모델이 실제 존재하는 파일/디렉토리를 확인하고
     * 다음 시도에서 올바른 경로를 사용할 수 있다.
     */
    private suspend fun tryAutoRecovery(
        arguments: JSONObject,
        errorOutput: String
    ): String {
        // 경로 관련 에러인지 확인
        if (!errorOutput.contains("No such file") &&
            !errorOutput.contains("not found") &&
            !errorOutput.contains("does not exist")) {
            return errorOutput
        }

        // arguments에서 path 추출
        val path = arguments.optString("path", "")
            .ifEmpty { arguments.optString("command", "") }

        if (path.isEmpty() || path == "/") {
            return errorOutput
        }

        // 부모 디렉토리 계산
        val parentPath = if (path.contains("/")) {
            path.substringBeforeLast("/").ifEmpty { "/" }
        } else {
            "."
        }

        Log.i(TAG, "에러 복구: '$path' 실패 → '$parentPath' 탐색")

        return try {
            val lsResult = toolRouter.execute(
                name = "shell",
                arguments = JSONObject().put("command", "ls -la $parentPath 2>/dev/null || echo 'Directory not found: $parentPath'")
            )
            "$errorOutput\n\n[Auto-Recovery] Listing '$parentPath':\n${lsResult.output}"
        } catch (e: Exception) {
            Log.w(TAG, "에러 복구 실패", e)
            errorOutput
        }
    }

    // ── 계획 생성 ───────────────────────────────────────────────

    /**
     * 사용자 메시지를 분석하여 실행 계획을 생성한다.
     * 파싱 실패 시 최대 [MAX_PARSE_RETRIES]회 재시도한다.
     */
    private suspend fun generatePlan(userMessage: String, envContext: String): ToolCallParser.ParseResult {
        val prompt = buildPlanPrompt(userMessage, envContext)

        for (attempt in 1..MAX_PARSE_RETRIES) {
            totalLlmCalls++
            Log.d(TAG, "계획 생성 시도 $attempt/$MAX_PARSE_RETRIES (총 호출: $totalLlmCalls)")

            val output = engine.generate(
                prompt = prompt,
                config = GenerateConfig.PLAN,
                grammar = PLAN_GRAMMAR
            )

            Log.d(TAG, "계획 LLM 출력: ${output.take(500)}")

            val result = ToolCallParser.parsePlan(output)
            if (result !is ToolCallParser.ParseError) {
                return result
            }

            Log.w(TAG, "계획 파싱 실패 (시도 $attempt): ${result.reason}")
        }

        return ToolCallParser.ParseError("", "계획 파싱 $MAX_PARSE_RETRIES 회 실패")
    }

    // ── 스텝 실행 ───────────────────────────────────────────────

    /** step_done만 허용하는 Grammar (강제 종료용) */
    private val STEP_DONE_ONLY_GRAMMAR = """
        root         ::= "<step_done>" summary-text "</step_done>"
        summary-text ::= summary-char+
        summary-char ::= [^\x00-\x1f<] | "<" [^/] | "</" [^s] | "</s" [^t]
    """.trimIndent()

    /** Grammar 강제 전환 기준 시도 횟수 */
    private val FORCE_STEP_DONE_AT = 5

    /** 완료 힌트 삽입 기준 시도 횟수 */
    private val HINT_STEP_DONE_AT = 3

    /**
     * 단일 스텝의 미니 에이전틱 루프를 실행한다.
     *
     * 4중 방어 전략:
     * 1. 프롬프트 강화 + few-shot (EXECUTION_SYSTEM_PROMPT에 반영됨)
     * 2. 완료 힌트 삽입 (3회 이상 시도 시)
     * 3. 반복 감지 자동 종료 (동일 도구+인자 2회 연속 시)
     * 4. Grammar 강제 전환 (5회 이상 시도 시 step_done만 허용)
     */
    private suspend fun executeStep(
        stepIndex: Int,
        task: String,
        allSteps: List<Step>,
        previousSummaries: List<String>,
        eventEmitter: suspend (AgentEvent) -> Unit
    ): StepResult {
        // ContextManager 형식의 대화 히스토리 (Observation Masking 적용됨)
        val conversationHistory = mutableListOf<ConversationTurn>()
        var attempts = 0
        var lastToolKey = ""  // 반복 감지용: "name:args"
        var lastToolResponse = ""  // 최종 자동 요약용

        while (attempts < MAX_STEP_ATTEMPTS && totalLlmCalls < MAX_TOTAL_CALLS) {
            attempts++
            totalLlmCalls++

            Log.d(TAG, "Step $stepIndex attempt $attempts/$MAX_STEP_ATTEMPTS (total calls: $totalLlmCalls)")

            // ── 방어 4: Grammar 동적 전환 ──
            val grammar = if (attempts >= FORCE_STEP_DONE_AT) {
                Log.i(TAG, "Grammar forced switch: STEP_DONE_ONLY (attempt $attempts)")
                STEP_DONE_ONLY_GRAMMAR
            } else {
                ACTION_GRAMMAR
            }

            // ContextManager를 통한 프롬프트 빌드 (Observation Masking + 토큰 예산 적용)
            val systemPrompt = buildExecutionSystemPrompt(toolRouter.getToolDefinitions())
            val prompt = contextManager.buildExecutionPrompt(
                systemPrompt = systemPrompt,
                plan = allSteps,
                currentStepIndex = stepIndex - 1,  // ContextManager는 0-based 인덱스
                previousSummaries = previousSummaries,
                conversationHistory = conversationHistory
            )

            val output = engine.generate(
                prompt = prompt,
                config = GenerateConfig.ACTION,
                grammar = grammar
            )

            Log.d(TAG, "Execution LLM output: ${output.take(500)}")

            val parseResult = ToolCallParser.parseAction(output)

            when (parseResult) {
                is ToolCallParser.StepDoneResult -> {
                    Log.d(TAG, "Step $stepIndex done: ${parseResult.summary}")
                    return StepResult(
                        summary = parseResult.summary,
                        success = true
                    )
                }

                is ToolCallParser.ToolCallResult -> {
                    // ── 방어 3: 반복 감지 ──
                    val currentToolKey = "${parseResult.name}:${parseResult.arguments}"
                    if (currentToolKey == lastToolKey) {
                        Log.i(TAG, "Repeat detected: same tool+args twice → auto step_done")
                        val autoSummary = lastToolResponse.take(200).ifEmpty { task }
                        return StepResult(
                            summary = "Auto-completed (repeat detected): $autoSummary",
                            success = true
                        )
                    }
                    lastToolKey = currentToolKey

                    eventEmitter(
                        AgentEvent.ToolCalled(
                            name = parseResult.name,
                            args = parseResult.arguments.toString()
                        )
                    )

                    val toolResult = toolRouter.execute(
                        name = parseResult.name,
                        arguments = parseResult.arguments
                    )

                    eventEmitter(AgentEvent.ToolResultReceived(toolResult.output))

                    // ── 에러 복구: 파일 경로 에러 시 자동 탐색 ──
                    val recoveredOutput = if (!toolResult.success) {
                        tryAutoRecovery(parseResult.arguments, toolResult.output)
                    } else {
                        toolResult.output
                    }

                    // ── 방어 2: 완료 힌트 삽입 ──
                    val toolOutputWithHint = if (attempts >= HINT_STEP_DONE_AT) {
                        "$recoveredOutput\n\n[System] You have called tools $attempts times. " +
                            "If the goal ('$task') is achieved, output " +
                            "<step_done>summary</step_done> now."
                    } else {
                        recoveredOutput
                    }

                    lastToolResponse = toolOutputWithHint

                    // ContextManager 형식: assistant(tool_call) + user(tool_response) 쌍
                    conversationHistory.add(
                        ConversationTurn(
                            role = "assistant",
                            content = output,
                            isToolCall = true
                        )
                    )
                    conversationHistory.add(
                        ConversationTurn(
                            role = "user",
                            content = "<tool_response>\n[Tool Result: ${parseResult.name}]\n$toolOutputWithHint\n</tool_response>",
                            isToolResponse = true
                        )
                    )

                    Log.d(TAG, "Tool result added (${parseResult.name}), proceeding to next attempt")
                }

                is ToolCallParser.ParseError -> {
                    Log.w(TAG, "Step $stepIndex parse error: ${parseResult.reason}")
                    conversationHistory.add(
                        ConversationTurn(role = "assistant", content = output)
                    )
                    conversationHistory.add(
                        ConversationTurn(
                            role = "user",
                            content = "[System] Invalid output format. " +
                                "Use <tool_call>{...}</tool_call> or " +
                                "<step_done>summary</step_done>."
                        )
                    )
                }

                is ToolCallParser.PlanResult -> {
                    Log.e(TAG, "Unexpected PlanResult during step execution")
                    conversationHistory.add(
                        ConversationTurn(role = "assistant", content = output)
                    )
                    conversationHistory.add(
                        ConversationTurn(
                            role = "user",
                            content = "[System] You are in step execution phase. " +
                                "Respond with <tool_call> or <step_done>."
                        )
                    )
                }
            }
        }

        // 최대 시도 초과 시 마지막 도구 결과로 자동 요약 생성
        val lastOutput = lastToolResponse.take(200).ifEmpty { task }
        val reason = if (totalLlmCalls >= MAX_TOTAL_CALLS) {
            "Total LLM call limit reached"
        } else {
            "Max step attempts reached ($MAX_STEP_ATTEMPTS)"
        }
        Log.w(TAG, "Step $stepIndex incomplete: $reason → auto summary")

        return StepResult(
            summary = "$lastOutput ($reason)",
            success = false
        )
    }

    // ── 최종 응답 생성 ──────────────────────────────────────────

    /**
     * 모든 스텝 완료 후 최종 응답을 생성한다.
     * 스트리밍 토큰 콜백을 통해 실시간으로 UI에 전달한다.
     */
    private suspend fun generateFinalResponse(
        userMessage: String,
        stepSummaries: List<String>,
        onToken: suspend (String) -> Unit
    ): String {
        totalLlmCalls++

        val prompt = buildFinalResponsePrompt(userMessage, stepSummaries)

        val result = engine.generate(
            prompt = prompt,
            config = GenerateConfig.CHAT,
            grammar = "",  // 자유 텍스트 생성 (Grammar 미적용)
            onToken = { token -> /* 코루틴 콜백 변환은 상위에서 처리 */ }
        )

        Log.d(TAG, "최종 응답 생성 완료: ${result.length}자")

        // Phase 3 방어: 반복 패턴 감지 및 절단 (Layer 2 안전망)
        val sanitized = RepetitionGuard.sanitize(result, stepSummaries)
        if (sanitized != result) {
            Log.w(TAG, "Phase 3 반복 감지 → 절단: ${result.length}자 → ${sanitized.length}자")
        }
        return sanitized
    }

    // ── 프롬프트 빌드 ───────────────────────────────────────────

    /**
     * 계획 추론용 프롬프트를 구성한다.
     * 환경 정보를 user 메시지 앞에 삽입하여 모델이 실제 파일시스템을 참조하도록 한다.
     */
    private fun buildPlanPrompt(userMessage: String, envContext: String): String {
        return buildString {
            append("<|im_start|>system\n")
            append(PLAN_SYSTEM_PROMPT)
            append("\n<|im_end|>\n")
            append("<|im_start|>user\n")
            append("[Environment]\n")
            append(envContext)
            append("\n\n[User Request]\n")
            append(userMessage)
            append("\n<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }
    }

    /**
     * 실행용 시스템 프롬프트를 구성한다.
     */
    private fun buildExecutionSystemPrompt(toolDefs: String): String {
        return buildString {
            append(EXECUTION_SYSTEM_PROMPT_PREFIX)
            append("\n\n# Tools\n\nYou have access to the following functions:\n\n")
            append(toolDefs)
            append("\n\n")
            append(EXECUTION_SYSTEM_PROMPT_SUFFIX)
        }
    }

    /**
     * 최종 응답 생성용 프롬프트를 구성한다.
     */
    private fun buildFinalResponsePrompt(
        userMessage: String,
        stepSummaries: List<String>
    ): String {
        return buildString {
            append("<|im_start|>system\n")
            append(FINAL_RESPONSE_SYSTEM_PROMPT)
            append("\n<|im_end|>\n")
            append("<|im_start|>user\n")
            append(userMessage)
            append("\n<|im_end|>\n")
            append("<|im_start|>assistant\n")
            append("작업이 완료되었습니다. 결과를 요약합니다.\n\n")
            stepSummaries.forEach { summary ->
                append("- $summary\n")
            }
            append("\n")
        }
    }

    // ── Grammar 상수 ────────────────────────────────────────────

    private val PLAN_GRAMMAR = """
        root        ::= "<plan>" ws plan-array ws "</plan>"
        plan-array  ::= "[" ws step ( "," ws step )* ws "]"
        step        ::= "{" ws step-key ws "," ws task-key ws "}"
        step-key    ::= "\"step\"" ws ":" ws [0-9]+
        task-key    ::= "\"task\"" ws ":" ws string
        string      ::= "\"" chars "\""
        chars       ::= char*
        char        ::= [^\x00-\x1f"\\] | "\\" escape
        escape      ::= ["\\/bfnrt] | "u" hexchar hexchar hexchar hexchar
        hexchar     ::= [0-9a-fA-F]
        ws          ::= [ \t\n]*
    """.trimIndent()

    private val ACTION_GRAMMAR = """
        root        ::= tool-call | step-done
        tool-call   ::= "<tool_call>" ws tool-json ws "</tool_call>"
        tool-json   ::= "{" ws "\"name\"" ws ":" ws "\"" tool-name "\"" ws "," ws "\"arguments\"" ws ":" ws arguments ws "}"
        tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep"
        step-done   ::= "<step_done>" summary-text "</step_done>"
        summary-text ::= summary-char+
        summary-char ::= [^\x00-\x1f<] | "<" [^/] | "</" [^s] | "</s" [^t]
        arguments   ::= "{" ws members ws "}" | "{" ws "}"
        members     ::= pair ( "," ws pair )*
        pair        ::= ws string ws ":" ws value
        value       ::= string | number | "true" | "false" | "null" | object | array
        string      ::= "\"" chars "\""
        chars       ::= char*
        char        ::= [^\x00-\x1f"\\] | "\\" escape
        escape      ::= ["\\/bfnrt] | "u" hexchar hexchar hexchar hexchar
        hexchar     ::= [0-9a-fA-F]
        number      ::= "-"? [0-9]+ ( "." [0-9]+ )?
        object      ::= "{" ws ( members )? ws "}"
        array       ::= "[" ws ( value ( "," ws value )* )? ws "]"
        ws          ::= [ \t\n]*
    """.trimIndent()

    // ── 프롬프트 템플릿 상수 ─────────────────────────────────────

    private val PLAN_SYSTEM_PROMPT = """
You are an agent that controls a Linux sandbox.
Analyze the user's request and create an action plan.

Available tools: shell, file_read, file_write, file_info, grep

Rules:
1. Each task must describe WHAT to achieve, not HOW.
2. Do NOT include tool names or literal file paths in the task field.
3. Use information from [Environment] to understand the actual filesystem.
4. Minimum 1 step, maximum 10 steps.
5. Output in <plan>[...]</plan> format.

GOOD task examples:
- "List files in the home directory"
- "Read the contents of the config file"
- "Install nginx package"

BAD task examples (DO NOT do this):
- "file_info: /path/to/directory" (includes tool name + placeholder path)
- "shell: ls -la /home" (includes tool name + command)
- "grep: /path/to/file" (includes tool name + placeholder path)

Output format:
<plan>
[{"step":1,"task":"description"},{"step":2,"task":"description"}]
</plan>
    """.trim()

    private val EXECUTION_SYSTEM_PROMPT_PREFIX = """
You are an agent executing a given task step.
Use the available tools to complete the step.
    """.trim()

    private val EXECUTION_SYSTEM_PROMPT_SUFFIX = """
Rules:
1. Call a tool: <tool_call>{"name":"tool_name","arguments":{...}}</tool_call>
2. Call only ONE tool at a time.
3. After receiving the tool result, decide if the goal is achieved.
4. If the goal IS achieved: <step_done>result summary</step_done>
5. Only call another tool if absolutely necessary for the goal.
6. Do NOT repeat the same tool call with the same arguments.
7. If a path does not exist, check [Auto-Recovery] listing for real paths.

Important: If the tool result shows success (exit code 0) with output, the step is likely done.
Do NOT repeat the same tool — output <step_done> instead.

Example 1:
<tool_call>{"name":"shell","arguments":{"command":"ls"}}</tool_call>
[Tool Result: shell] [exit: 0] file1.txt file2.txt
→ <step_done>Found file1.txt and file2.txt in current directory</step_done>

Example 2:
<tool_call>{"name":"shell","arguments":{"command":"apt install nginx"}}</tool_call>
[Tool Result: shell] [exit: 0] Setting up nginx...
→ <step_done>nginx package installed successfully</step_done>
    """.trim()

    private val FINAL_RESPONSE_SYSTEM_PROMPT = """
You are an agent that controls a Linux sandbox.
Summarize the task results concisely for the user.

Rules:
1. Include only necessary technical details.
2. You MUST write your entire response in Korean (한국어). Every sentence must be in Korean.
3. Be concise. Each sentence must provide NEW information.
4. NEVER repeat the same phrase or sentence more than once.
5. If a step failed, state what failed and why.
6. Stop writing once all results are summarized.
    """.trim()
}
