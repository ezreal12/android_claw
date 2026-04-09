package com.example.qwenagent.agent

/**
 * ChatML 형식의 프롬프트 템플릿 상수와 유틸리티.
 *
 * prompt-templates.md / grammar-spec.md 기반으로 정확한 프롬프트 문자열을 관리한다.
 * ContextManager가 이 상수들을 사용하여 최종 프롬프트를 조립한다.
 *
 * 파일 구조:
 *   1. ChatML 래핑 유틸리티 함수
 *   2. 시스템 프롬프트 상수
 *   3. GBNF Grammar 상수
 */
object PromptBuilder {

    // ── ChatML 래핑 유틸리티 ─────────────────────────────────────

    /** system 역할로 래핑 */
    fun wrapSystem(content: String): String =
        "<|im_start|>system\n$content\n<|im_end|>\n"

    /** user 역할로 래핑 */
    fun wrapUser(content: String): String =
        "<|im_start|>user\n$content\n<|im_end|>\n"

    /** assistant 역할로 래핑 (완결된 턴) */
    fun wrapAssistant(content: String): String =
        "<|im_start|>assistant\n$content\n<|im_end|>\n"

    /** assistant 역할 시작 (생성 프롬프트 끝에 사용) */
    fun startAssistant(): String =
        "<|im_start|>assistant\n"

    /** 도구 결과를 user 역할의 <tool_response>로 래핑 */
    fun wrapToolResponse(toolName: String, result: String): String =
        wrapUser("<tool_response>\n[Tool Result: $toolName]\n$result\n</tool_response>")

    // ── 계획 추론용 시스템 프롬프트 ──────────────────────────────

    /**
     * 계획 추론용 시스템 프롬프트.
     * 사용자 요청을 분석하여 실행 계획(스텝 목록)을 JSON으로 출력하도록 지시한다.
     *
     * 토큰 추정: ~320 토큰
     */
    const val PLAN_SYSTEM_PROMPT: String = """You are an agent that controls a Linux sandbox.
Analyze the user's request and create an action plan.

Available tools: shell, file_read, file_write, file_info, grep

Rules:
1. Each task must describe WHAT to achieve, not HOW.
2. Do NOT include tool names or literal file paths in the task field.
3. Minimum 1 step, maximum 10 steps.
4. Output in <plan>[...]</plan> format.

Output format:
<plan>
[{"step":1,"task":"description"},{"step":2,"task":"description"}]
</plan>"""

    // ── 스텝 실행용 시스템 프롬프트 ──────────────────────────────

    /**
     * 스텝 실행용 시스템 프롬프트 (도구 정의 제외).
     * 도구 정의는 ToolRouter.getToolDefinitions()에서 동적으로 가져온다.
     *
     * 사용법:
     *   val fullSystemPrompt = EXECUTION_SYSTEM_PROMPT_PREFIX +
     *                          toolRouter.getToolDefinitions() +
     *                          EXECUTION_SYSTEM_PROMPT_SUFFIX
     *
     * 토큰 추정: ~455 토큰 (도구 정의 포함)
     */
    const val EXECUTION_SYSTEM_PROMPT_PREFIX: String =
        """You are an agent executing a given task step.
Use the available tools to complete the step.

# Tools

You have access to the following functions:

"""

    const val EXECUTION_SYSTEM_PROMPT_SUFFIX: String = """

Rules:
1. Call a tool: <tool_call>{"name":"tool_name","arguments":{...}}</tool_call>
2. Call only ONE tool at a time.
3. Check the tool result, call another tool only if needed.
4. When step is complete: <step_done>summary</step_done>
5. Only output step_done when the current step is fully completed."""

    /**
     * 완전한 실행용 시스템 프롬프트를 조립한다.
     *
     * @param toolDefinitions ToolRouter.getToolDefinitions()의 반환값
     * @return 실행용 시스템 프롬프트 전문
     */
    fun buildExecutionSystemPrompt(toolDefinitions: String): String =
        EXECUTION_SYSTEM_PROMPT_PREFIX + toolDefinitions + EXECUTION_SYSTEM_PROMPT_SUFFIX

    // ── PLAN_GRAMMAR (GBNF) ─────────────────────────────────────

    /**
     * 계획 추론용 GBNF Grammar.
     * 출력을 <plan>[{...}, ...]</plan> 형식으로 제한한다.
     */
    const val PLAN_GRAMMAR: String = """root        ::= "<plan>" ws plan-array ws "</plan>"
plan-array  ::= "[" ws step ( "," ws step )* ws "]"
step        ::= "{" ws step-key ws "," ws task-key ws "}"
step-key    ::= "\"step\"" ws ":" ws [0-9]+
task-key    ::= "\"task\"" ws ":" ws string

string      ::= "\"" chars "\""
chars       ::= char*
char        ::= [^\x00-\x1f"\\] | "\\" escape
escape      ::= ["\\/bfnrt] | "u" hexchar hexchar hexchar hexchar
hexchar     ::= [0-9a-fA-F]
ws          ::= [ \t\n]*"""

    // ── ACTION_GRAMMAR (GBNF) ───────────────────────────────────

    /**
     * 스텝 실행용 GBNF Grammar.
     * 도구 호출(<tool_call>) 또는 스텝 완료(<step_done>)만 허용한다.
     */
    const val ACTION_GRAMMAR: String = """root        ::= tool-call | step-done

tool-call   ::= "<tool_call>" ws tool-json ws "</tool_call>"
tool-json   ::= "{" ws "\"name\"" ws ":" ws "\"" tool-name "\"" ws "," ws "\"arguments\"" ws ":" ws arguments ws "}"
tool-name   ::= "shell" | "file_read" | "file_write" | "file_info" | "grep" | "watch_notify"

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
ws          ::= [ \t\n]*"""
}
