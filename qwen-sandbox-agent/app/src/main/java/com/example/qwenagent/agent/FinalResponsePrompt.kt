package com.example.qwenagent.agent

/**
 * Phase 3(최종 응답) 프롬프트 빌더.
 *
 * 불변식: 스텝 결과는 **user 턴**에 넣고 assistant 턴은 **비워** 둔다.
 * assistant 턴에 결과를 prefill 하면 모델이 "이미 요약을 마쳤다"고 판단하여
 * 마무리 한 줄만 출력하고 EOS 로 종료한다(실측: 6토큰 "작업 완료.").
 *
 * Android 의존성이 없어 JVM 단위 테스트로 구조를 고정한다.
 */
object FinalResponsePrompt {

    private val SYSTEM_PROMPT = """
You are an agent that controls a Linux sandbox.
Write the final answer to the user's request using the step results provided.

Rules:
1. Answer the user's request directly. If the request asks for a list, output the list.
2. Include every concrete value from the step results (file names, paths, counts, command output).
3. You MUST write your entire response in Korean (한국어). Every sentence must be in Korean.
4. Never claim the task is complete without showing the result content itself.
5. If a step failed, state what failed and why.
6. Be concise. Each sentence must provide NEW information. Never repeat the same sentence twice.
    """.trimIndent()

    fun build(userMessage: String, stepSummaries: List<String>): String = buildString {
        append("<|im_start|>system\n")
        append(SYSTEM_PROMPT)
        append("\n<|im_end|>\n")
        append("<|im_start|>user\n")
        append(userMessage)
        append("\n\n[Step Results]\n")
        if (stepSummaries.isEmpty()) {
            append("(no steps were executed)\n")
        } else {
            stepSummaries.forEach { summary ->
                append("- ")
                append(summary)
                append('\n')
            }
        }
        append("\n[Answer requirements]\n")
        append("- Use ONLY the step results above.\n")
        append("- If the user asked for a list, output the actual items.\n")
        append("<|im_end|>\n")
        append("<|im_start|>assistant\n")
    }
}
