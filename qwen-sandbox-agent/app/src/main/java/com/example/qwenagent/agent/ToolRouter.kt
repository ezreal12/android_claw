package com.example.qwenagent.agent

import com.example.qwenagent.util.AppLog as Log
import org.json.JSONObject

/**
 * 도구 이름으로 적절한 [Tool] 인스턴스를 찾아 실행하는 라우터.
 *
 * 사용 흐름:
 * 1. 앱 초기화 시 [registerTool]로 도구 등록
 * 2. LLM이 `<tool_call>` 출력 → [ToolCallParser]가 파싱
 * 3. 파싱된 name/arguments로 [execute] 호출
 * 4. [getToolDefinitions]로 시스템 프롬프트용 도구 설명 생성
 */
class ToolRouter {

    companion object {
        private const val TAG = "ToolRouter"
    }

    private val tools = mutableMapOf<String, Tool>()

    /**
     * 도구를 등록한다.
     * 이미 같은 이름의 도구가 등록되어 있으면 덮어쓴다.
     *
     * @param tool 등록할 도구 인스턴스
     */
    fun registerTool(tool: Tool) {
        if (tools.containsKey(tool.name)) {
            Log.w(TAG, "도구 '${tool.name}' 덮어쓰기 등록")
        }
        tools[tool.name] = tool
        Log.d(TAG, "도구 등록: ${tool.name}")
    }

    /**
     * 도구를 실행한다.
     *
     * @param name 도구 이름 (ACTION_GRAMMAR의 tool-name과 일치)
     * @param arguments 도구 인자 (GBNF로 유효성 보장된 JSON)
     * @return 실행 결과. 도구를 찾을 수 없으면 실패 결과 반환.
     */
    suspend fun execute(name: String, arguments: JSONObject): ToolResult {
        val tool = tools[name]
        if (tool == null) {
            Log.e(TAG, "등록되지 않은 도구: $name")
            return ToolResult(
                success = false,
                output = "[error] Unknown tool: $name. Available: ${tools.keys.joinToString(", ")}",
                rawLength = 0
            )
        }

        Log.d(TAG, "도구 실행: $name, arguments=${arguments.toString().take(200)}")

        return try {
            val result = tool.execute(arguments)
            Log.d(TAG, buildString {
                append("도구 결과: $name, success=${result.success}")
                append(", outputLen=${result.output.length}")
                append(", rawLen=${result.rawLength}")
            })
            result
        } catch (e: Exception) {
            Log.e(TAG, "도구 실행 중 예외: $name", e)
            ToolResult(
                success = false,
                output = "[error] Tool execution failed: ${e.message}",
                rawLength = 0
            )
        }
    }

    /**
     * 시스템 프롬프트에 포함할 도구 정의 목록을 생성한다.
     * Qwen3 tool calling 형식에 맞춰 JSON 라인으로 출력한다.
     *
     * @return 도구 정의 문자열 (`<tools>...</tools>` 래핑 포함)
     */
    fun getToolDefinitions(): String {
        if (tools.isEmpty()) {
            Log.w(TAG, "등록된 도구 없음")
            return "<tools>\n</tools>"
        }

        val definitions = tools.values.joinToString("\n") { tool ->
            """{"type":"function","function":{"name":"${tool.name}","description":"${tool.description}","parameters":${tool.parametersSchema}}}"""
        }

        return "<tools>\n$definitions\n</tools>"
    }

    /**
     * 등록된 도구 이름 목록을 반환한다.
     */
    fun getRegisteredToolNames(): List<String> = tools.keys.toList()

    /**
     * 등록된 도구 수를 반환한다.
     */
    fun toolCount(): Int = tools.size
}
