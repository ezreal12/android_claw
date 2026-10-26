package com.example.qwenagent.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * LogRing 회전/상한 동작 검증.
 * Android 의존성이 없으므로 JVM 로컬 테스트로 실행된다.
 */
class LogRingTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun line(i: Int): String = "LINE%04d".format(i) + "x".repeat(54) + "\n" // 약 63 bytes

    private fun chunks(dir: File): List<File> =
        dir.listFiles { f -> f.isFile && f.name.startsWith(LogRing.FILE_PREFIX) }
            ?.sortedBy { it.name } ?: emptyList()

    @Test
    fun `상한 이하에서는 단일 청크에 누적된다`() {
        val dir = tmp.newFolder("logs")
        val ring = LogRing(dir, chunkBytes = 200, maxChunks = 3)

        ring.append(line(0))
        ring.append(line(1))
        ring.close()

        val files = chunks(dir)
        assertEquals(1, files.size)
        assertTrue(files[0].readText().contains("LINE0000"))
        assertTrue(files[0].readText().contains("LINE0001"))
    }

    @Test
    fun `청크가 차면 다음 인덱스로 회전한다`() {
        val dir = tmp.newFolder("logs")
        val ring = LogRing(dir, chunkBytes = 100, maxChunks = 3)

        ring.append(line(0))
        ring.append(line(1))
        ring.close()

        val files = chunks(dir)
        assertEquals(2, files.size)
    }

    @Test
    fun `청크 수를 넘으면 가장 오래된 청크가 삭제된다`() {
        val dir = tmp.newFolder("logs")
        val ring = LogRing(dir, chunkBytes = 100, maxChunks = 3)

        repeat(10) { i -> ring.append(line(i)) }
        ring.close()

        val files = chunks(dir)
        assertEquals(3, files.size)

        val all = files.joinToString("") { it.readText() }
        assertFalse("가장 오래된 로그는 사라져야 한다", all.contains("LINE0000"))
        assertTrue("마지막 로그는 남아야 한다", all.contains("LINE0009"))
    }

    @Test
    fun `전체 보관량은 상한을 넘지 않는다`() {
        val dir = tmp.newFolder("logs")
        val chunk = 100L
        val maxChunks = 3
        val ring = LogRing(dir, chunkBytes = chunk, maxChunks = maxChunks)

        repeat(10) { i -> ring.append(line(i)) }
        ring.close()

        // 청크 하나는 회전 직전에 상한을 약간 넘을 수 있으므로 여유 1줄을 허용한다.
        val cap = chunk * maxChunks + 80
        assertTrue("total=${ring.totalBytes()} cap=$cap", ring.totalBytes() <= cap)
    }

    @Test
    fun `재시작하면 최신 청크에 이어 쓴다`() {
        val dir = tmp.newFolder("logs")

        val first = LogRing(dir, chunkBytes = 500, maxChunks = 3)
        first.append(line(0))
        first.close()

        val second = LogRing(dir, chunkBytes = 500, maxChunks = 3)
        second.append(line(1))
        second.close()

        val files = chunks(dir)
        assertEquals(1, files.size)
        val content = files[0].readText()
        assertTrue(content.contains("LINE0000"))
        assertTrue(content.contains("LINE0001"))
    }
}
