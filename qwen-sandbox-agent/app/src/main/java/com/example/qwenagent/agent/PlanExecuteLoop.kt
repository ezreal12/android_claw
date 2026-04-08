package com.example.qwenagent.agent

import android.util.Log
import com.example.qwenagent.engine.GenerateConfig
import com.example.qwenagent.engine.LlmEngine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
 */
class PlanExecuteLoop(
    private val engine: LlmEngine,
    private val toolRouter: ToolRouter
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

        // ── Phase 1: 계획 추론 ──────────────────────────────────
        Log.i(TAG, "Phase 1: 계획 추론 시작")

        val planResult = generatePlan(userMessage)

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

            stepSummaries.add("스텝 ${index + 1}: ${stepResult.summary}")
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

    // ── 계획 생성 ───────────────────────────────────────────────

    /**
     * 사용자 메시지를 분석하여 실행 계획을 생성한다.
     * 파싱 실패 시 최대 [MAX_PARSE_RETRIES]회 재시도한다.
     */
    private suspend fun generatePlan(userMessage: String): ToolCallParser.ParseResult {
        val prompt = buildPlanPrompt(userMessage)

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
        val conversationTurns = mutableListOf<ConversationTurn>()
        var attempts = 0
        var lastToolKey = ""  // 반복 감지용: "name:args"

        while (attempts < MAX_STEP_ATTEMPTS && totalLlmCalls < MAX_TOTAL_CALLS) {
            attempts++
            totalLlmCalls++

            Log.d(TAG, "스텝 $stepIndex 시도 $attempts/$MAX_STEP_ATTEMPTS (총 호출: $totalLlmCalls)")

            // ── 방어 4: Grammar 동적 전환 ──
            val grammar = if (attempts >= FORCE_STEP_DONE_AT) {
                Log.i(TAG, "Grammar 강제 전환: STEP_DONE_ONLY (시도 $attempts)")
                STEP_DONE_ONLY_GRAMMAR
            } else {
                ACTION_GRAMMAR
            }

            val prompt = buildExecutionPrompt(
                allSteps = allSteps,
                currentStepIndex = stepIndex,
                task = task,
                previousSummaries = previousSummaries,
                conversationTurns = conversationTurns
            )

            val output = engine.generate(
                prompt = prompt,
                config = GenerateConfig.ACTION,
                grammar = grammar
            )

            Log.d(TAG, "실행 LLM 출력: ${output.take(500)}")

            val parseResult = ToolCallParser.parseAction(output)

            when (parseResult) {
                is ToolCallParser.StepDoneResult -> {
                    Log.d(TAG, "스텝 $stepIndex 완료: ${parseResult.summary}")
                    return StepResult(
                        summary = parseResult.summary,
                        success = true
                    )
                }

                is ToolCallParser.ToolCallResult -> {
                    // ── 방어 3: 반복 감지 ──
                    val currentToolKey = "${parseResult.name}:${parseResult.arguments}"
                    if (currentToolKey == lastToolKey) {
                        Log.i(TAG, "반복 감지: 동일 도구+인자 2회 연속 → 자동 step_done")
                        val autoSummary = conversationTurns.lastOrNull()?.toolOutput
                            ?.take(200) ?: task
                        return StepResult(
                            summary = "자동 완료 (반복 감지): $autoSummary",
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

                    // ── 방어 2: 완료 힌트 삽입 ──
                    val toolOutputWithHint = if (attempts >= HINT_STEP_DONE_AT) {
                        "${toolResult.output}\n\n[시스템 알림] 도구를 ${attempts}회 호출했습니다. " +
                            "이 스텝의 목표('$task')가 달성되었다면 " +
                            "<step_done>요약</step_done>을 출력하세요."
                    } else {
                        toolResult.output
                    }

                    conversationTurns.add(
                        ConversationTurn(
                            assistantOutput = output,
                            toolName = parseResult.name,
                            toolOutput = toolOutputWithHint
                        )
                    )

                    Log.d(TAG, "도구 결과 추가 (${parseResult.name}), 다음 시도로 진행")
                }

                is ToolCallParser.ParseError -> {
                    Log.w(TAG, "스텝 $stepIndex 파싱 실패: ${parseResult.reason}")
                    conversationTurns.add(
                        ConversationTurn(
                            assistantOutput = output,
                            toolName = null,
                            toolOutput = "[시스템] 출력 형식 오류. " +
                                "<tool_call>{...}</tool_call> 또는 " +
                                "<step_done>요약</step_done> 형식으로 출력하세요."
                        )
                    )
                }

                is ToolCallParser.PlanResult -> {
                    Log.e(TAG, "스텝 실행 중 예상치 못한 PlanResult")
                    conversationTurns.add(
                        ConversationTurn(
                            assistantOutput = output,
                            toolName = null,
                            toolOutput = "[시스템] 현재는 스텝 실행 단계입니다. " +
                                "<tool_call> 또는 <step_done>으로 응답하세요."
                        )
                    )
                }
            }
        }

        // 최대 시도 초과 시 마지막 도구 결과로 자동 요약 생성
        val lastOutput = conversationTurns.lastOrNull()?.toolOutput?.take(200) ?: task
        val reason = if (totalLlmCalls >= MAX_TOTAL_CALLS) {
            "전체 LLM 호출 한도 도달"
        } else {
            "스텝 최대 시도 횟수 도달 ($MAX_STEP_ATTEMPTS)"
        }
        Log.w(TAG, "스텝 $stepIndex 미완료: $reason → 자동 요약 생성")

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
        return result
    }

    // ── 프롬프트 빌드 ───────────────────────────────────────────

    /**
     * 계획 추론용 프롬프트를 구성한다.
     */
    private fun buildPlanPrompt(userMessage: String): String {
        return buildString {
            append("<|im_start|>system\n")
            append(PLAN_SYSTEM_PROMPT)
            append("\n<|im_end|>\n")
            append("<|im_start|>user\n")
            append(userMessage)
            append("\n<|im_end|>\n")
            append("<|im_start|>assistant\n")
        }
    }

    /**
     * 스텝 실행용 프롬프트를 구성한다.
     * 적응형 실행: 이전 도구 결과를 대화 히스토리로 포함한다.
     */
    private fun buildExecutionPrompt(
        allSteps: List<Step>,
        currentStepIndex: Int,
        task: String,
        previousSummaries: List<String>,
        conversationTurns: List<ConversationTurn>
    ): String {
        val toolDefs = toolRouter.getToolDefinitions()

        return buildString {
            // 시스템 프롬프트
            append("<|im_start|>system\n")
            append(buildExecutionSystemPrompt(toolDefs))
            append("\n<|im_end|>\n")

            // 초기 사용자 메시지 (계획 + 이전 결과 + 현재 스텝)
            append("<|im_start|>user\n")
            append(buildStepUserMessage(allSteps, currentStepIndex, task, previousSummaries))
            append("\n<|im_end|>\n")

            // 적응형 실행: 대화 턴 히스토리
            for (turn in conversationTurns) {
                // assistant 턴 (도구 호출 또는 이전 출력)
                append("<|im_start|>assistant\n")
                append(turn.assistantOutput)
                append("\n<|im_end|>\n")

                // user 턴 (도구 결과 피드백)
                append("<|im_start|>user\n")
                if (turn.toolName != null) {
                    append("<tool_response>\n")
                    append("[도구 결과: ${turn.toolName}]\n")
                    append(turn.toolOutput)
                    append("\n</tool_response>")
                } else {
                    // 파싱 실패 등의 시스템 피드백
                    append(turn.toolOutput)
                }
                append("\n<|im_end|>\n")
            }

            // 마지막 assistant 시작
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
     * 스텝 실행의 초기 사용자 메시지를 구성한다.
     */
    private fun buildStepUserMessage(
        allSteps: List<Step>,
        currentStepIndex: Int,
        task: String,
        previousSummaries: List<String>
    ): String {
        return buildString {
            // 현재 계획
            append("현재 계획:\n")
            append(allSteps.joinToString(",", "[", "]") { step ->
                """{"step":${step.step},"task":"${step.task}"}"""
            })
            append("\n\n")

            // 이전 스텝 결과
            append("이전 스텝 결과:\n")
            if (previousSummaries.isEmpty()) {
                append("(없음)")
            } else {
                previousSummaries.forEach { summary ->
                    append("- $summary\n")
                }
            }
            append("\n\n")

            // 현재 스텝
            append("현재 스텝: 스텝 $currentStepIndex - $task")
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
            append("작업이 완료되었습니다. 수행한 내용을 요약합니다.\n\n")
            stepSummaries.forEach { summary ->
                append("- $summary\n")
            }
            append("\n")
        }
    }

    // ── 내부 데이터 클래스 ───────────────────────────────────────

    /**
     * 적응형 실행을 위한 대화 턴 정보.
     * assistant의 출력과 그에 대한 도구 결과(또는 시스템 피드백)를 쌍으로 보관한다.
     */
    private data class ConversationTurn(
        val assistantOutput: String,
        val toolName: String?,
        val toolOutput: String
    )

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
당신은 리눅스 샌드박스를 제어하는 에이전트입니다.
사용자 요청을 분석하여 구체적인 작업 스텝을 계획하세요.

사용 가능한 도구:
- shell: 셸 명령 실행
- file_read: 파일 읽기 (줄 범위 지정 가능)
- file_write: 파일 생성/수정
- file_info: 파일 메타데이터 조회
- grep: 패턴 검색

규칙:
1. 각 스텝은 독립적으로 실행 가능한 단위로 분리
2. 최소 1개, 최대 10개 스텝
3. 이전 스텝 결과에 의존하는 경우 task에 명시
4. <plan>[...]</plan> 형식으로 출력

출력 형식:
<plan>
[{"step":1,"task":"작업 설명"},{"step":2,"task":"작업 설명"}]
</plan>
    """.trim()

    private val EXECUTION_SYSTEM_PROMPT_PREFIX = """
당신은 주어진 작업 스텝을 실행하는 에이전트입니다.
도구를 사용하여 스텝을 완료하세요.
    """.trim()

    private val EXECUTION_SYSTEM_PROMPT_SUFFIX = """
규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 실행 결과를 확인하고, 목표 달성 여부를 판단
4. 목표가 달성되었으면 반드시: <step_done>결과 요약</step_done>
5. 추가 도구 호출은 목표 달성에 반드시 필요한 경우에만

중요: 도구 실행 결과가 정상(exit code 0)이면 대부분 스텝이 완료된 것입니다.
결과가 나왔으면 같은 도구를 반복하지 말고 step_done을 출력하세요.

예시 1:
<tool_call>{"name":"shell","arguments":{"command":"ls"}}</tool_call>
[도구 결과: shell] [exit: 0] file1.txt file2.txt
→ <step_done>현재 디렉토리에 file1.txt, file2.txt 파일이 있습니다</step_done>

예시 2:
<tool_call>{"name":"shell","arguments":{"command":"apt install nginx"}}</tool_call>
[도구 결과: shell] [exit: 0] Setting up nginx...
→ <step_done>nginx 패키지 설치 완료</step_done>
    """.trim()

    private val FINAL_RESPONSE_SYSTEM_PROMPT = """
당신은 리눅스 샌드박스를 제어하는 에이전트입니다.
사용자의 요청에 대한 작업 결과를 간결하게 요약하여 보고하세요.
기술적 세부사항은 필요한 만큼만 포함하고, 사용자가 이해하기 쉽게 작성하세요.
    """.trim()
}
