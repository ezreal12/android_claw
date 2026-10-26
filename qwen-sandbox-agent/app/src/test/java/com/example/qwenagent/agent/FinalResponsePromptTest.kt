package com.example.qwenagent.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 최종 응답 프롬프트 구조 검증.
 *
 * 회귀 방지 대상:
 * 스텝 결과를 assistant 턴에 prefill 하면 모델이 "이미 요약했다"고 판단하여
 * 마무리 한 줄만 출력하고 EOS 로 끝난다(실측: 6토큰 "작업 완료.").
 */
class FinalResponsePromptTest {

    private val userMessage = "List the files in the current directory"
    private val summaries = listOf(
        "Step 1: Found the following files in the current directory: ggml-hexagon, npu-agent.log, profileInstalled, and tmp."
    )

    @Test
    fun `스텝 결과는 user 턴에 포함된다`() {
        val prompt = FinalResponsePrompt.build(userMessage, summaries)

        val assistantIdx = prompt.lastIndexOf("<|im_start|>assistant")
        assertTrue("assistant 턴 시작 토큰이 있어야 한다", assistantIdx > 0)

        val beforeAssistant = prompt.substring(0, assistantIdx)
        assertTrue("사용자 요청이 user 턴에 있어야 한다", beforeAssistant.contains(userMessage))
        assertTrue("스텝 결과가 user 턴에 있어야 한다", beforeAssistant.contains("ggml-hexagon"))
        assertTrue("스텝 결과가 user 턴에 있어야 한다", beforeAssistant.contains("npu-agent.log"))
    }

    @Test
    fun `assistant 턴은 비어 있다`() {
        val prompt = FinalResponsePrompt.build(userMessage, summaries)

        val assistantTurn = prompt.substringAfterLast("<|im_start|>assistant")
        assertTrue(
            "assistant 턴에 prefill 이 있으면 모델이 조기 종료한다. 실제='$assistantTurn'",
            assistantTurn.isBlank()
        )
    }

    @Test
    fun `정답을 미리 써넣지 않는다`() {
        val prompt = FinalResponsePrompt.build(userMessage, summaries)

        assertFalse("완료 문구를 prefill 하면 안 된다", prompt.contains("작업이 완료되었습니다"))
        assertFalse("요약 예고 문구를 prefill 하면 안 된다", prompt.contains("결과를 요약합니다"))
    }

    @Test
    fun `프롬프트는 assistant 토큰으로 끝난다`() {
        val prompt = FinalResponsePrompt.build(userMessage, summaries)

        assertTrue(
            "생성 시작 지점이 assistant 턴이어야 한다",
            prompt.trimEnd().endsWith("<|im_start|>assistant")
        )
    }
}
