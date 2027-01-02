package com.jaewon.malgeul

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 서버 공유 단어 API(/api/v1/words) URL 파생 및 쿼리 인코딩 검증 (v1.0.1).
 */
class CustomWordsUrlPolicyTest {

    @Test
    fun `기본 테일넷 주소에서 words 엔드포인트 파생`() {
        val url = ServerUrlPolicy.wordsUrl("100.64.0.10")
        assertEquals("http://100.64.0.10:8000/api/v1/words", url)
    }

    @Test
    fun `명시 포트와 기존 엔드포인트 경로가 포함된 주소 정규화`() {
        val fromTranscribe = ServerUrlPolicy.wordsUrl("http://100.64.0.10:9000/api/v1/transcribe")
        val fromWords = ServerUrlPolicy.wordsUrl("http://100.64.0.10:9000/api/v1/words")
        assertEquals("http://100.64.0.10:9000/api/v1/words", fromTranscribe)
        assertEquals("http://100.64.0.10:9000/api/v1/words", fromWords)
    }

    @Test
    fun `비테일넷 주소 및 빈 주소는 words URL 거부`() {
        assertNull(ServerUrlPolicy.wordsUrl(""))
        assertNull(ServerUrlPolicy.wordsUrl("http://example.com:8000"))
        assertNull(ServerUrlPolicy.wordsUrl("not a url"))
    }

    @Test
    fun `DELETE 쿼리 파라미터 한글 및 특수문자 인코딩`() {
        val ok = ServerUrlPolicy.validate("100.64.0.10") as ServerUrlPolicy.Validation.Ok
        val deleteFrom = ServerUrlPolicy.wordsDeleteUrl(ok, from = "지피유 테스트&1")
        assertNotNull(deleteFrom)
        assertTrue(deleteFrom!!.startsWith("http://100.64.0.10:8000/api/v1/words?from="))
        assertTrue(!deleteFrom.contains(" "))
        assertTrue(deleteFrom.contains("%26"))

        val deleteHint = ServerUrlPolicy.wordsDeleteUrl(ok, hintWord = "설희")
        assertNotNull(deleteHint)
        assertTrue(deleteHint!!.startsWith("http://100.64.0.10:8000/api/v1/words?hint_word="))
    }

    @Test
    fun `DELETE 파라미터가 비어 있으면 null 반환`() {
        val ok = ServerUrlPolicy.validate("100.64.0.10") as ServerUrlPolicy.Validation.Ok
        assertNull(ServerUrlPolicy.wordsDeleteUrl(ok, from = null, hintWord = null))
        assertNull(ServerUrlPolicy.wordsDeleteUrl(ok, from = "   ", hintWord = ""))
    }
}
