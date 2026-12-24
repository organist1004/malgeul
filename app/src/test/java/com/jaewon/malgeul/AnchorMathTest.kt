package com.jaewon.malgeul

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 앵커 배치 순수 계산의 경계값 검증 (v0.8.15).
 * density 2.0 기준으로 추정 띠는 (64+16)dp × 2 = 160px이다.
 */
class AnchorMathTest {

    private val density = 2.0f
    private val screenHeight = 1920
    private val viewHeight = 150

    @Test
    fun `분류 - 빈 영역과 과대 경계`() {
        assertEquals(AnchorMath.BoundsKind.EMPTY, AnchorMath.classify(0, 100, screenHeight))
        assertEquals(AnchorMath.BoundsKind.EMPTY, AnchorMath.classify(100, 0, screenHeight))
        assertEquals(AnchorMath.BoundsKind.NORMAL, AnchorMath.classify(100, 960, screenHeight))
        assertEquals(AnchorMath.BoundsKind.OVERSIZED, AnchorMath.classify(100, 961, screenHeight))
    }

    @Test
    fun `정상 bounds - 입력 박스 위에 배치`() {
        val d = AnchorMath.anchorDecision(
            top = 1000, bottom = 1156, width = 1080, height = 156,
            viewHeight = viewHeight, screenHeight = screenHeight,
            density = density, keyboardTop = null
        )!!
        assertEquals(AnchorMath.Mode.ABOVE, d.mode)
        // 버튼 아래쪽 끝 = 상단 - 간격
        assertEquals(1000 - AnchorMath.GAP_PX, d.y + viewHeight)
    }

    @Test
    fun `정상 bounds - 위에 공간이 없으면 아래에 배치`() {
        val d = AnchorMath.anchorDecision(
            top = 50, bottom = 206, width = 1080, height = 156,
            viewHeight = viewHeight, screenHeight = screenHeight,
            density = density, keyboardTop = null
        )!!
        assertEquals(AnchorMath.Mode.BELOW, d.mode)
        assertEquals(206 + AnchorMath.GAP_PX, d.y)
    }

    @Test
    fun `과대 bounds - bottom 기준으로 추정하고 버튼은 추정 상단보다 확실히 위에`() {
        val d = AnchorMath.anchorDecision(
            top = 200, bottom = 1700, width = 1080, height = 1500,
            viewHeight = viewHeight, screenHeight = screenHeight,
            density = density, keyboardTop = null
        )!!
        assertEquals(AnchorMath.Mode.ABOVE_ESTIMATE, d.mode)
        assertEquals(1700 - 160, d.estimatedBarTop)
        // 버튼 아래쪽 끝이 추정 상단에서 간격만큼 위에 있다 — 바를 덮지 않는다.
        assertEquals(d.estimatedBarTop!! - AnchorMath.GAP_PX, d.y + viewHeight)
    }

    @Test
    fun `과대 bounds - 키보드가 열려 있으면 추정의 기준 하단을 키보드 상단으로 당긴다`() {
        val d = AnchorMath.anchorDecision(
            top = 0, bottom = 1900, width = 1080, height = 1900,
            viewHeight = viewHeight, screenHeight = screenHeight,
            density = density, keyboardTop = 1200
        )!!
        assertEquals(AnchorMath.Mode.ABOVE_ESTIMATE, d.mode)
        assertEquals(1200 - 160, d.estimatedBarTop)
        // 버튼 전체가 키보드 상단보다 위에 있다.
        assertTrue(d.y + viewHeight <= 1200)
    }

    @Test
    fun `과대 bounds - 고정 추정이 실측 필드 상단보다 아래면 필드 상단으로 당긴다`() {
        // 컨테이너 하단이 필드보다 훨씬 아래까지 뻗은 경우: bottom
        // 기준 추정 상단(1700-160=1540)이 실측 필드 상단(1400)보다
        // 아래라, 추정대로 두면 버튼이 필드 안쪽에 걸린다 (v0.8.17).
        val d = AnchorMath.anchorDecision(
            top = 200, bottom = 1700, width = 1080, height = 1500,
            viewHeight = viewHeight, screenHeight = screenHeight,
            density = density, keyboardTop = null, fieldTop = 1400
        )!!
        assertEquals(AnchorMath.Mode.ABOVE_ESTIMATE, d.mode)
        assertEquals(1400, d.estimatedBarTop)
        assertEquals(1400 - AnchorMath.GAP_PX, d.y + viewHeight)
    }

    @Test
    fun `과대 bounds - 고정 추정이 실측 필드 상단보다 위면 추정을 유지한다`() {
        // 일반적인 경우: 추정 상단(1540)이 필드 상단(1600)보다 위 —
        // 바가 필드 위에 여유 공간을 포함하므로 추정을 그대로 쓴다.
        val d = AnchorMath.anchorDecision(
            top = 200, bottom = 1700, width = 1080, height = 1500,
            viewHeight = viewHeight, screenHeight = screenHeight,
            density = density, keyboardTop = null, fieldTop = 1600
        )!!
        assertEquals(AnchorMath.Mode.ABOVE_ESTIMATE, d.mode)
        assertEquals(1700 - 160, d.estimatedBarTop)
    }

    @Test
    fun `빈 bounds - 결정 없음`() {
        assertNull(
            AnchorMath.anchorDecision(
                top = 0, bottom = 0, width = 0, height = 0,
                viewHeight = viewHeight, screenHeight = screenHeight,
                density = density, keyboardTop = null
            )
        )
    }

    @Test
    fun `폴백 - 키보드 상단 기준에서는 입력 바 추정 띠를 건너뛴다`() {
        val y = AnchorMath.fallbackY(
            keyboardTop = 1200, windowBottom = null,
            screenHeight = screenHeight, viewHeight = viewHeight, density = density
        )
        assertEquals(1200 - 160 - AnchorMath.GAP_PX - viewHeight, y)
    }

    @Test
    fun `버튼 하단 목표에서 창 y 역산 - 뮤즈 앱 실측 회귀`() {
        // 2026-12-24 Fold6·뮤즈 앱 실측: bar.top=2023, viewHeight=147,
        // 적용된 y=1868. 버튼 하단 목표는 2023-8=2015이고, 인셋 147로
        // 역산한 창 y가 적용값과 일치해야 한다.
        assertEquals(2015, AnchorMath.buttonBottomForWindowY(1868, 147))
        assertEquals(1868, AnchorMath.windowYForButtonBottom(2015, 147))
    }

    @Test
    fun `실측 보정량 - 실제 버튼이 목표보다 아래면 음수, 위면 양수`() {
        // 실측 세 건의 패턴: 버튼 중심이 bar.top에 걸려 하단이 목표보다
        // 약 81px 아래에 있었다 — 보정량은 그만큼 위로 올려야 한다.
        assertEquals(-81, AnchorMath.correctionDelta(2015, 2096))
        assertEquals(0, AnchorMath.correctionDelta(2015, 2015))
        assertEquals(40, AnchorMath.correctionDelta(2015, 1975))
    }

    @Test
    fun `폴백 - 키보드가 없으면 창 하단, 그것도 없으면 화면 하단 기준`() {
        val byWindow = AnchorMath.fallbackY(
            keyboardTop = null, windowBottom = 1920,
            screenHeight = screenHeight, viewHeight = viewHeight, density = density
        )
        assertEquals(1920 - 160 - AnchorMath.GAP_PX - viewHeight, byWindow)
        val byScreen = AnchorMath.fallbackY(
            keyboardTop = null, windowBottom = null,
            screenHeight = screenHeight, viewHeight = viewHeight, density = density
        )
        assertEquals(byWindow, byScreen)
    }
}
