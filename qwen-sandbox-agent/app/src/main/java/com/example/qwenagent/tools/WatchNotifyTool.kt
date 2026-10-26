package com.example.qwenagent.tools

import com.example.qwenagent.util.AppLog as Log
import com.example.qwenagent.agent.Tool
import com.example.qwenagent.agent.ToolResult
import com.example.qwenagent.watch.EmotionClassifier
import com.example.qwenagent.watch.WatchConnectionManager
import org.json.JSONObject

/**
 * 사용자의 스마트워치에 알림을 보내는 도구.
 *
 * LLM이 작업 결과, 발견사항 등을 사용자에게 즉시 알려야 할 때 호출한다.
 * 워치의 로봇 눈 표정이 변하고, 진동이 발생하며,
 * 알림 메시지가 워치 알림 리스트에 저장된다.
 *
 * GBNF Grammar의 tool-name에 "watch_notify"가 등록되어 있어야 한다.
 */
class WatchNotifyTool(
    private val watchConnection: WatchConnectionManager
) : Tool {

    companion object {
        private const val TAG = "WatchNotifyTool"
        private val VALID_EMOTIONS = setOf("HAPPY", "SAD", "SURPRISED", "CURIOUS", "STAR")
    }

    override val name = "watch_notify"

    override val description = "Send a notification to the user's smartwatch. " +
        "The watch robot eye will change expression and vibrate. " +
        "Use when you want to alert the user about important results, " +
        "task completion, or findings they should know about."

    override val parametersSchema = """{"type":"object","properties":{"message":{"type":"string","description":"Short notification message (max 200 chars)"},"emotion":{"type":"string","description":"Optional emotion: HAPPY, SAD, SURPRISED, CURIOUS, STAR"}},"required":["message"]}"""

    override suspend fun execute(arguments: JSONObject): ToolResult {
        val message = arguments.optString("message", "")
        if (message.isBlank()) {
            Log.w(TAG, "Empty message")
            return ToolResult(success = false, output = "[error] Message is empty", rawLength = 0)
        }

        // emotion 파라미터가 유효하면 사용, 아니면 키워드 분류
        val emotion = arguments.optString("emotion", "").uppercase()
            .takeIf { it in VALID_EMOTIONS }
            ?: EmotionClassifier.classify(message)

        Log.i(TAG, "Sending notification: [$emotion] ${message.take(50)}")

        return try {
            watchConnection.sendTaskCompletion(
                emotion = emotion,
                message = message.take(200),
                vibrate = true
            )
            ToolResult(
                success = true,
                output = "Notification sent to watch: [$emotion] ${message.take(100)}",
                rawLength = message.length
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send notification", e)
            ToolResult(
                success = false,
                output = "[error] Failed to send watch notification: ${e.message}",
                rawLength = 0
            )
        }
    }
}
