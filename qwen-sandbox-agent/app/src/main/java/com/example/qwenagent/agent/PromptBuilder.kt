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
        wrapUser("<tool_response>\n[도구 결과: $toolName]\n$result\n</tool_response>")

    // ── 계획 추론용 시스템 프롬프트 ──────────────────────────────

    /**
     * 계획 추론용 시스템 프롬프트.
     * 사용자 요청을 분석하여 실행 계획(스텝 목록)을 JSON으로 출력하도록 지시한다.
     *
     * 토큰 추정: ~320 토큰
     */
    const val PLAN_SYSTEM_PROMPT: String = """당신은 리눅스 샌드박스를 제어하는 에이전트입니다.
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
        """당신은 주어진 작업 스텝을 실행하는 에이전트입니다.
도구를 사용하여 스텝을 완료하세요.

# Tools

You have access to the following functions:

"""

    const val EXECUTION_SYSTEM_PROMPT_SUFFIX: String = """

규칙:
1. 도구 호출: <tool_call>{"name":"도구명","arguments":{...}}</tool_call>
2. 한번에 1개 도구만 호출
3. 도구 결과를 확인하고 필요하면 추가 호출
4. 스텝 완료 시: <step_done>요약</step_done>
5. 현재 스텝이 완전히 완료되었을 때만 step_done 출력"""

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
ws          ::= [ \t\n]*"""
}
