package com.example.qwenagent.tools

/**
 * 도구 출력 잘라내기 유틸리티.
 * 컨텍스트 윈도우를 효율적으로 사용하기 위해 출력을 제한한다.
 */
object OutputTruncator {

    /**
     * 머리+꼬리 잘라내기 (shell 도구용).
     *
     * 원본이 headChars + tailChars 이하면 그대로 반환.
     * 초과 시 머리 headChars + 생략 표시 + 꼬리 tailChars 형태로 반환.
     *
     * @param text 원본 텍스트
     * @param headChars 머리 보존 글자 수
     * @param tailChars 꼬리 보존 글자 수
     * @return Pair(잘린 출력, 원본 길이)
     */
    fun truncate(text: String, headChars: Int, tailChars: Int): Pair<String, Int> {
        val rawLength = text.length
        val maxChars = headChars + tailChars
        if (rawLength <= maxChars) {
            return Pair(text, rawLength)
        }

        val omitted = rawLength - maxChars
        val truncated = text.take(headChars) +
            "\n[...${omitted}자 생략...]\n" +
            text.takeLast(tailChars)
        return Pair(truncated, rawLength)
    }

    /**
     * 머리만 잘라내기 (file_read 도구용).
     *
     * @param text 원본 텍스트
     * @param maxChars 최대 글자 수
     * @param totalLines 원본 총 줄 수
     * @param shownLines 표시된 줄 수
     * @return Pair(잘린 출력, 원본 길이)
     */
    fun headOnly(
        text: String,
        maxChars: Int,
        totalLines: Int = 0,
        shownLines: Int = 0
    ): Pair<String, Int> {
        val rawLength = text.length
        if (rawLength <= maxChars) {
            return Pair(text, rawLength)
        }

        val suffix = if (totalLines > 0) {
            "\n[...잘림: 총 ${totalLines}줄 중 ${shownLines}줄 표시]"
        } else {
            "\n[...${rawLength - maxChars}자 잘림]"
        }
        val truncated = text.take(maxChars) + suffix
        return Pair(truncated, rawLength)
    }

    /**
     * 줄 수 제한 잘라내기 (grep 도구용).
     *
     * @param lines 매칭된 줄 목록
     * @param maxLines 최대 줄 수
     * @param totalMatches 전체 매칭 수
     * @return Pair(잘린 출력, 전체 매칭 수)
     */
    fun limitLines(
        lines: List<String>,
        maxLines: Int,
        totalMatches: Int
    ): Pair<String, Int> {
        val shown = lines.take(maxLines)
        val result = shown.joinToString("\n")
        val truncated = if (totalMatches > maxLines) {
            result + "\n[...총 ${totalMatches}건 중 ${maxLines}건 표시]"
        } else {
            result
        }
        return Pair(truncated, totalMatches)
    }
}
