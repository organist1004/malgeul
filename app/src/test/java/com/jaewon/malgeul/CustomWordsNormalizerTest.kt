package com.jaewon.malgeul

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * CustomWords normalization and duplicate-detection tests (v1_0_2, Row 164).
 * Follows Row 82 rule: no dots inside Kotlin JUnit test method names.
 */
class CustomWordsNormalizerTest {

    @Test
    fun `앞뒤 공백 제거 및 내부 연속 공백 단일화`() {
        assertEquals("주여 오소서", CustomWordsNormalizer.displayTerm("   주여\t\n   오소서  "))
        assertEquals("holy spirit", CustomWordsNormalizer.normalize("  Holy   Spirit\t "))
    }

    @Test
    fun `영문 대소문자 구분 없이 중복 힌트 단어 검출`() {
        val existing = listOf("Kyrie Eleison", "설희", "Whisper")
        assertEquals("Kyrie Eleison", CustomWordsNormalizer.findDuplicateHint("  kyrie   eleison ", existing))
        assertEquals("Whisper", CustomWordsNormalizer.findDuplicateHint("WHISPER", existing))
    }

    @Test
    fun `한글 공백 정규화 후 중복 검출`() {
        val existing = listOf("오르가니스트 협회", "말글 앱")
        assertEquals("오르가니스트 협회", CustomWordsNormalizer.findDuplicateHint(" 오르가니스트   협회 ", existing))
        assertNull(CustomWordsNormalizer.findDuplicateHint("오르가니스트협회", existing))
    }

    @Test
    fun `빈 문자열 및 미등록 단어는 null 반환`() {
        val existing = listOf("Malgeul")
        assertNull(CustomWordsNormalizer.findDuplicateHint("", existing))
        assertNull(CustomWordsNormalizer.findDuplicateHint("   \t  ", existing))
        assertNull(CustomWordsNormalizer.findDuplicateHint("Organist", existing))
    }

    @Test
    fun `교정 규칙은 원본과 대상이 모두 같을 때만 중복 처리`() {
        val existing = listOf(WordCorrection(from = "지피유", to = "GPU"))
        val dup = CustomWordsNormalizer.findExactDuplicateCorrection("  지피유 ", " gpu ", existing)
        assertNotNull(dup)
        assertEquals("지피유", dup!!.from)
        assertEquals("GPU", dup.to)
        assertNull(CustomWordsNormalizer.findExactDuplicateCorrection("지피유", "CPU", existing))
    }
}
