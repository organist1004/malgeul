package com.jaewon.malgeul

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun `폴드 펼친 화면 - 뮤즈 앱 입력창 포커스(구형 metrics 968px여도 펼친 오른쪽 끝에 고정)`() {
        val viewWidth = 147
        val marginPx = 16
        // Fold6 펼친 화면(1856x2160)에서 서비스 WindowMetrics가 접힌 폭(968)에
        // 고착된 상태를 재현해도, 실측 입력창 bounds(0..1856)의 오른쪽 끝에 고정돼야 한다.
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 0,
            anchorRight = 1856,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 968,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(1856 - marginPx - viewWidth, x)
        assertTrue(x > 968)
    }

    @Test
    fun `폴드 펼친 화면 - 가운데 정렬된 좁은 입력창도 입력창 오른쪽 끝에 고정`() {
        val viewWidth = 147
        val marginPx = 16
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 228,
            anchorRight = 1628,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(1628 - marginPx - viewWidth, x)
    }

    @Test
    fun `폴드 접은 화면(커버) - 오른쪽·왼쪽 엣지 기준 배치`() {
        val viewWidth = 147
        val marginPx = 16
        val rightX = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 0,
            anchorRight = 968,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(968 - marginPx - viewWidth, rightX)
        val leftX = AnchorMath.anchorX(
            alignRight = false,
            anchorLeft = 0,
            anchorRight = 968,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(marginPx, leftX)
    }

    @Test
    fun `분할화면 좌·우 창 - 각 창 입력창 오른쪽 끝에 고정`() {
        val viewWidth = 147
        val marginPx = 16
        val leftPaneX = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 0,
            anchorRight = 920,
            windowLeft = 0,
            windowRight = 920,
            screenWidth = 1856,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(920 - marginPx - viewWidth, leftPaneX)
        val rightPaneX = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 936,
            anchorRight = 1856,
            windowLeft = 936,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(1856 - marginPx - viewWidth, rightPaneX)
    }

    @Test
    fun `가로 회전 및 bounds 누락 폴백`() {
        val viewWidth = 147
        val marginPx = 16
        // 가로 회전 (2160px)
        val landscapeX = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = null,
            anchorRight = null,
            windowLeft = 0,
            windowRight = 2160,
            screenWidth = 2160,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(2160 - marginPx - viewWidth, landscapeX)
        // 모든 bounds 누락 시 screenWidth 폴백
        val fallbackX = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = null,
            anchorRight = null,
            windowLeft = null,
            windowRight = null,
            screenWidth = 1856,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(1856 - marginPx - viewWidth, fallbackX)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면 - 비대칭 EditText만 잡혀도 창 오른쪽 끝에 고정`() {
        val viewWidth = 147
        val marginPx = 21
        // 실측 image_5f011e.png (968x2242): EditText가 오른쪽 마이크·음성 버튼을
        // 제외하고 [180..661]로 끝나는 비대칭 하위 필드여도 창 오른쪽 끝(968)에 고정.
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 180,
            anchorRight = 661,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(968 - marginPx - viewWidth, x)
        assertEquals(800, x)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면 - 전체 입력 캡슐을 잡으면 캡슐 오른쪽 끝 기준`() {
        val viewWidth = 147
        val marginPx = 21
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 48,
            anchorRight = 920,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(920 - marginPx - viewWidth, x)
    }

    @Test
    fun `비대칭 하위 입력란 - 왼쪽 정렬 시에도 창 왼쪽 끝으로 폴백`() {
        val viewWidth = 147
        val marginPx = 21
        val x = AnchorMath.anchorX(
            alignRight = false,
            anchorLeft = 307,
            anchorRight = 788,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = viewWidth,
            marginPx = marginPx
        )
        assertEquals(marginPx, x)
    }

    @Test
    fun `Gemini 앱 폴드6 펼친 화면 - 중앙 정렬 캡슐(isBarContainer=true)은 창 외곽이 아닌 캡슐 우측 끝 고정`() {
        val viewWidth = 147
        val marginPx = 21
        // Fold6 펼친 화면(1856x2160) 중앙 정렬 입력 캡슐 [280..1576]
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 280,
            anchorRight = 1576,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = viewWidth,
            marginPx = marginPx,
            isBarContainer = true
        )
        assertEquals(1576 - marginPx - viewWidth, x)
        assertEquals(1408, x)
    }

    @Test
    fun `Gemini 앱 폴드6 펼친 화면 - 원시 EditText가 양쪽 20% 초과 여백이면 빈 외곽으로 튀지 않음`() {
        val viewWidth = 147
        val marginPx = 21
        // 중앙 캡슐 내부 EditText [400..1280] (leftGap=400=21.6%, rightGap=576=31.0%)
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 400,
            anchorRight = 1280,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = viewWidth,
            marginPx = marginPx,
            isBarContainer = false
        )
        assertEquals(1280 - marginPx - viewWidth, x)
    }

    @Test
    fun `Gemini 앱 폴드6 펼친 화면 - 사이드바 + 우측 채팅 캡슐(isBarContainer=true)은 캡슐 우측 끝 고정`() {
        val viewWidth = 147
        val marginPx = 21
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 580,
            anchorRight = 1736,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = viewWidth,
            marginPx = marginPx,
            isBarContainer = true
        )
        assertEquals(1736 - marginPx - viewWidth, x)
    }

    @Test
    fun `Gemini 앱 폴드6 펼친 화면(v096) - 중앙 정렬 캡슐(12_5%~87_5%, childCount=1)은 스킵하지 않고 채택`() {
        // Fold6 펼친 화면(1856px, density 2.625 → maxDualSideExpand=262px)
        // 내부 부분 래퍼 [340..1355](~73%) → 실제 캡슐 [232..1624](12.5%~87.5%, childCount=1)
        val skipTrueCapsule = AnchorMath.isOuterCenteringWrapper(
            prevLeft = 340,
            prevRight = 1355,
            candidateLeft = 232,
            candidateRight = 1624,
            candidateChildCount = 1,
            windowLeft = 0,
            windowRight = 1856,
            maxDualSideExpandPx = 262
        )
        assertEquals(false, skipTrueCapsule)

        // 이후 실제 캡슐 [232..1624] → 창 전체 폭 외곽 정렬 래퍼 [0..1856]은 스킵
        val skipOuterWrapper = AnchorMath.isOuterCenteringWrapper(
            prevLeft = 232,
            prevRight = 1624,
            candidateLeft = 0,
            candidateRight = 1856,
            candidateChildCount = 1,
            windowLeft = 0,
            windowRight = 1856,
            maxDualSideExpandPx = 262
        )
        assertEquals(true, skipOuterWrapper)

        // 채택된 실제 캡슐 우측 끝(1624)에 정확히 앵커 배치
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 232,
            anchorRight = 1624,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(1624 - 21 - 147, x)
        assertEquals(1456, x)
    }

    @Test
    fun `Gemini 앱 폴드6 펼친 화면(v096) - 중앙 정렬 캡슐이 부분 래퍼 대비 양쪽 100dp 초과 확장돼도 채택`() {
        // density 2.0 → maxDualSideExpand=200px, 부분 래퍼 [500..1355] → 실제 캡슐 [232..1624]
        val skipTrueCapsule = AnchorMath.isOuterCenteringWrapper(
            prevLeft = 500,
            prevRight = 1355,
            candidateLeft = 232,
            candidateRight = 1624,
            candidateChildCount = 4,
            windowLeft = 0,
            windowRight = 1856,
            maxDualSideExpandPx = 200
        )
        assertEquals(false, skipTrueCapsule)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면(v096) - 기존 전체 폭 캡슐 회귀 없음`() {
        val skipFoldedBar = AnchorMath.isOuterCenteringWrapper(
            prevLeft = 48,
            prevRight = 920,
            candidateLeft = 0,
            candidateRight = 968,
            candidateChildCount = 1,
            windowLeft = 0,
            windowRight = 968,
            maxDualSideExpandPx = 262
        )
        assertEquals(false, skipFoldedBar)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면 키보드 내림(v097) - 하단 전체 캡슐(48~920)은 캡슐 우측 끝 채택`() {
        val skipFoldedBottomBar = AnchorMath.isOuterCenteringWrapper(
            prevLeft = 48,
            prevRight = 920,
            candidateLeft = 0,
            candidateRight = 968,
            candidateChildCount = 1,
            windowLeft = 0,
            windowRight = 968,
            maxDualSideExpandPx = 262
        )
        assertEquals(false, skipFoldedBottomBar)
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 48,
            anchorRight = 920,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(920 - 21 - 147, x)
        assertEquals(752, x)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면 키보드 내림(v097) - 부분 래퍼가 isBarContainer=true여도 창 우측 끝으로 폴백`() {
        // 접힌 화면(968px)에서 [+][EditText] 부분 래퍼 [48..709] (좌측 여백 5%, 우측 여백 26.8%)가
        // isBarContainer=true로 잘못 넘어와도 우측 끝(968) 기준으로 배치된다.
        val x = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 48,
            anchorRight = 709,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(968 - 21 - 147, x)
        assertEquals(800, x)
    }

    @Test
    fun `키보드 하강 정착 예약(v098) - 후속 null 유지 창 이벤트는 취소하지 않고 상승·재하강에서만 취소`() {
        // 후속 TYPE_WINDOWS_CHANGED(prevKbTop=null, nowKbTop=null): 취소하면 안 됨
        assertEquals(false, AnchorMath.shouldCancelImeDropSettle(isImeRising = false, isImeDropping = false))
        // 키보드가 다시 올라오는 경우: 취소해야 함
        assertEquals(true, AnchorMath.shouldCancelImeDropSettle(isImeRising = true, isImeDropping = false))
        // 새 하강 시퀀스가 시작되는 경우: 기존 예약을 새 시퀀스로 교체하기 위해 취소해야 함
        assertEquals(true, AnchorMath.shouldCancelImeDropSettle(isImeRising = false, isImeDropping = true))
    }

    @Test
    fun `키보드 하강 다단계 재조회(v098) - 최종 하단 캡슐 bounds로 Y와 우측 끝 X 재확정`() {
        // 중간 시점(150ms): EditText만 [180..615], top=1600 -> 최종 시점(550ms): 캡슐 [48..920], top=2023
        val viewWidth = 147
        val viewHeight = 147
        val marginPx = 21
        val finalDecision = AnchorMath.anchorDecision(
            top = 2023,
            bottom = 2170,
            width = 872,
            height = 147,
            viewHeight = viewHeight,
            screenHeight = 2242,
            density = 2.625f,
            keyboardTop = null
        )!!
        assertEquals(AnchorMath.Mode.ABOVE, finalDecision.mode)
        assertEquals(2023 - AnchorMath.GAP_PX - viewHeight, finalDecision.y)
        val finalX = AnchorMath.anchorX(
            alignRight = true,
            anchorLeft = 48,
            anchorRight = 920,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = viewWidth,
            marginPx = marginPx,
            isBarContainer = true
        )
        assertEquals(920 - marginPx - viewWidth, finalX)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면(v099) - 풀폭 캡슐(44~924)은 키보드 올림내림 모두 캡슐 우측 끝 채택`() {
        val res = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 44,
            anchorRight = 924,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(false, res.fallbackUsed)
        assertEquals(924 - 21 - 147, res.x)
        assertEquals(756, res.x)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면(v099) - 부분 래퍼(44~780)는 isBarContainer=true여도 창 우측 끝 폴백`() {
        val res = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 44,
            anchorRight = 780,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(true, res.fallbackUsed)
        assertEquals(968 - 21 - 147, res.x)
        assertEquals(800, res.x)
    }

    @Test
    fun `Gemini 앱 폴드6 접힌 화면(v099) - 중앙 내부 EditText(180~709)도 창 우측 끝 폴백`() {
        val res = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 180,
            anchorRight = 709,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(true, res.fallbackUsed)
        assertEquals(800, res.x)
    }

    @Test
    fun `Gemini 앱 폴드6 펼친 화면(v099) - 중앙 정렬 캡슐(232~1624) 회귀 없음`() {
        val res = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 232,
            anchorRight = 1624,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(false, res.fallbackUsed)
        assertEquals(1624 - 21 - 147, res.x)
        assertEquals(1456, res.x)
    }

    @Test
    fun `Gemini 호스트 패키지 판별(v0911) - googlequicksearchbox와 bard 매칭`() {
        assertEquals(true, AnchorMath.isGeminiPackage("com.google.android.googlequicksearchbox"))
        assertEquals(true, AnchorMath.isGeminiPackage("com.google.android.apps.bard"))
        assertEquals(false, AnchorMath.isGeminiPackage("com.kakao.talk"))
        assertEquals(false, AnchorMath.isGeminiPackage(null))
    }

    @Test
    fun `Fold6 실측 재현(v0911) - 접힘 키보드 내림 field 253_610 패딩 오차 포함 캡슐 채택`() {
        // SM-F956W 실측: winW=968, field=[253,2179][610,2284] (height=105)
        val ok = AnchorMath.enclosesFieldForBar(
            fieldLeft = 253,
            fieldTop = 2179,
            fieldRight = 610,
            fieldBottom = 2284,
            candLeft = 44,
            candTop = 2183,   // 4px 반올림/패딩 오차 (기존 v0910에서는 탈락)
            candRight = 924,
            candBottom = 2290,
            minRightExtendPx = 105,
            maxBarHeightPx = 336,
            verticalTolerancePx = 15
        )
        assertEquals(true, ok)
        val res = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 44,
            anchorRight = 924,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(false, res.fallbackUsed)
        assertEquals(756, res.x)
    }

    @Test
    fun `Fold6 실측 재현(v0911) - 접힘 키보드 올림 field 200_663 캡슐 채택`() {
        // SM-F956W 실측: winW=968, keyboard ON, field=[200,1364][663,1469]
        val ok = AnchorMath.enclosesFieldForBar(
            fieldLeft = 200,
            fieldTop = 1364,
            fieldRight = 663,
            fieldBottom = 1469,
            candLeft = 44,
            candTop = 1320,
            candRight = 924,
            candBottom = 1520,
            minRightExtendPx = 105,
            maxBarHeightPx = 336,
            verticalTolerancePx = 15
        )
        assertEquals(true, ok)
        val res = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 44,
            anchorRight = 924,
            windowLeft = 0,
            windowRight = 968,
            screenWidth = 968,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = true
        )
        assertEquals(false, res.fallbackUsed)
        assertEquals(756, res.x)
    }

    @Test
    fun `기종 독립 form 판정(v0913) - Fold6 및 Fold8 커버와 펼침 구분`() {
        // Fold6 커버 (968x2376) -> folded
        assertTrue(AnchorMath.isNarrowForm(windowWidthPx = 968, windowHeightPx = 2376))
        // Fold6 펼침 (1856x2160) -> unfolded
        assertFalse(AnchorMath.isNarrowForm(windowWidthPx = 1856, windowHeightPx = 2160))
        // Fold8 커버 실측 폭(1119, 1243, 1248) -> 모두 folded (키보드 ON으로 창 높이 줄어도 fullScreenHeight로 유지)
        assertTrue(AnchorMath.isNarrowForm(windowWidthPx = 1119, windowHeightPx = 2520))
        assertTrue(AnchorMath.isNarrowForm(windowWidthPx = 1243, windowHeightPx = 2520))
        assertTrue(AnchorMath.isNarrowForm(windowWidthPx = 1248, windowHeightPx = 2520))
        assertTrue(AnchorMath.isNarrowForm(windowWidthPx = 1248, windowHeightPx = 1469, fullScreenHeightPx = 2520))
        // Fold8 펼침 추정 (~2448x2200) -> unfolded
        assertFalse(AnchorMath.isNarrowForm(windowWidthPx = 2448, windowHeightPx = 2200))
    }

    @Test
    fun `Fold8 펼침 실측(v0913) - 제미나이 형제 버튼(마이크·Live) 포함 캡슐 우측 끝 확장`() {
        val editLeft = 457
        val editTop = 1651
        val editRight = 1885
        val editBottom = 1756
        val siblings = listOf(
            // 제미나이 자체 마이크 아이콘
            AnchorMath.RectBox(left = 1894, top = 1645, right = 1954, bottom = 1762),
            // 파란 Live 버튼
            AnchorMath.RectBox(left = 1974, top = 1639, right = 2134, bottom = 1768),
            // 다른 수직 띠의 무관한 UI 버튼 (무시되어야 함)
            AnchorMath.RectBox(left = 2000, top = 200, right = 2400, bottom = 300),
            // 전체 화면 래퍼 (maxCandidateWidthPx로 무시되어야 함)
            AnchorMath.RectBox(left = 0, top = 1600, right = 2448, bottom = 1800)
        )
        val expanded = AnchorMath.expandBandRightEdge(
            fieldLeft = editLeft,
            fieldTop = editTop,
            fieldRight = editRight,
            fieldBottom = editBottom,
            candidates = siblings,
            maxHorizontalGapPx = 420,
            verticalTolerancePx = 42,
            maxBandHeightPx = 336,
            maxCandidateWidthPx = 2203
        )
        assertEquals(editLeft, expanded.left)
        assertEquals(2134, expanded.right)
    }

    @Test
    fun `Fold8 커버 anchorXResult(v0913) - winW 1248에서도 기종 독립 화면비로 좁은 창 판정`() {
        val res = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 200,
            anchorRight = 800,
            windowLeft = 0,
            windowRight = 1248,
            screenWidth = 1248,
            viewWidth = 147,
            marginPx = 21,
            isBarContainer = false,
            windowHeight = 2520,
            fullScreenHeight = 2520
        )
        assertTrue(res.fallbackUsed)
        assertEquals(1248 - 21 - 147, res.x)
    }

    @Test
    fun `버튼 상대 크기 비율 앵커(v0914) - Fold6과 Fold8 접은 및 펼친 4가지 너비 검증`() {
        val btnW = 147
        val marginPx = 21

        // 1) Fold6 접은 화면 (968x2376): 버튼 상대 너비 ≈ 15%
        val fold6FoldedRatio = AnchorMath.buttonWidthRatio(btnW, 968)
        assertTrue(fold6FoldedRatio in 0.14f..0.17f)
        val fold6FoldedRight = AnchorMath.unfoldedButtonRelativeAnchorX(true, 0, 968, 968, btnW, marginPx)
        val fold6FoldedLeft = AnchorMath.unfoldedButtonRelativeAnchorX(false, 0, 968, 968, btnW, marginPx)
        assertEquals(968 - marginPx - btnW, fold6FoldedRight)
        assertEquals(marginPx, fold6FoldedLeft)

        // 2) Fold6 펼친 화면 (1856x2160): 버튼 상대 너비 ≈ 8%
        val fold6UnfoldedRatio = AnchorMath.buttonWidthRatio(btnW, 1856)
        assertTrue(fold6UnfoldedRatio in 0.06f..0.09f)
        val fold6UnfoldedRight = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 400,
            anchorRight = 1400,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = false,
            windowHeight = 2160,
            fullScreenHeight = 2160,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(fold6UnfoldedRight.fallbackUsed)
        assertEquals(1856 - marginPx - btnW, fold6UnfoldedRight.x)
        assertTrue(fold6UnfoldedRight.x >= 0 && fold6UnfoldedRight.x + btnW <= 1856)

        val fold6UnfoldedLeft = AnchorMath.anchorXResult(
            alignRight = false,
            anchorLeft = 400,
            anchorRight = 1400,
            windowLeft = 0,
            windowRight = 1856,
            screenWidth = 1856,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = false,
            windowHeight = 2160,
            fullScreenHeight = 2160,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(fold6UnfoldedLeft.fallbackUsed)
        assertEquals(marginPx, fold6UnfoldedLeft.x)
        assertTrue(fold6UnfoldedLeft.x >= 0 && fold6UnfoldedLeft.x + btnW <= 1856)

        // 3) Fold8 접은 화면 (1248x2520): 버튼 상대 너비 ≈ 12%
        val fold8FoldedRatio = AnchorMath.buttonWidthRatio(btnW, 1248)
        assertTrue(fold8FoldedRatio in 0.11f..0.14f)
        val fold8FoldedRight = AnchorMath.unfoldedButtonRelativeAnchorX(true, 0, 1248, 1248, btnW, marginPx)
        val fold8FoldedLeft = AnchorMath.unfoldedButtonRelativeAnchorX(false, 0, 1248, 1248, btnW, marginPx)
        assertEquals(1248 - marginPx - btnW, fold8FoldedRight)
        assertEquals(marginPx, fold8FoldedLeft)

        // 4) Fold8 펼친 화면 (2448x2200): 버튼 상대 너비 ≈ 6%
        val fold8UnfoldedRatio = AnchorMath.buttonWidthRatio(btnW, 2448)
        assertTrue(fold8UnfoldedRatio in 0.05f..0.08f)
        val fold8UnfoldedRight = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 457,
            anchorRight = 1885,
            windowLeft = 0,
            windowRight = 2448,
            screenWidth = 2448,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = false,
            windowHeight = 2200,
            fullScreenHeight = 2200,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(fold8UnfoldedRight.fallbackUsed)
        assertEquals(2448 - marginPx - btnW, fold8UnfoldedRight.x)
        assertTrue(fold8UnfoldedRight.x >= 0 && fold8UnfoldedRight.x + btnW <= 2448)

        val fold8UnfoldedLeft = AnchorMath.anchorXResult(
            alignRight = false,
            anchorLeft = 457,
            anchorRight = 1885,
            windowLeft = 0,
            windowRight = 2448,
            screenWidth = 2448,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = false,
            windowHeight = 2200,
            fullScreenHeight = 2200,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(fold8UnfoldedLeft.fallbackUsed)
        assertEquals(marginPx, fold8UnfoldedLeft.x)
        assertTrue(fold8UnfoldedLeft.x >= 0 && fold8UnfoldedLeft.x + btnW <= 2448)
    }

    @Test
    fun `접힌 화면 끝 정렬 공통 적용(v0915) - Fold6 실측 barRight 895와 fieldRight 873에서도 x는 800`() {
        val winW = 968
        val winH = 2376
        val btnW = 147
        val marginPx = 21

        // 1) ime=1469, isBar=true (gemini-band-expanded [200,1311][895,1417]) -> 기존 727, 수정 후 800
        val expandedBar = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 200,
            anchorRight = 895,
            windowLeft = 0,
            windowRight = winW,
            screenWidth = winW,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = true,
            windowHeight = 1469,
            fullScreenHeight = winH,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(expandedBar.fallbackUsed)
        assertEquals(800, expandedBar.x)

        // 2) ime=1469, isBar=false (source=field [95,1164][873,1290]) -> 기존 705, 수정 후 800
        val fieldOnly = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 95,
            anchorRight = 873,
            windowLeft = 0,
            windowRight = winW,
            screenWidth = winW,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = false,
            windowHeight = 1469,
            fullScreenHeight = winH,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(fieldOnly.fallbackUsed)
        assertEquals(800, fieldOnly.x)

        // 3) ime=off (barRight=842) -> 동일하게 800 유지
        val imeOff = AnchorMath.anchorXResult(
            alignRight = true,
            anchorLeft = 44,
            anchorRight = 842,
            windowLeft = 0,
            windowRight = winW,
            screenWidth = winW,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = true,
            windowHeight = winH,
            fullScreenHeight = winH,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(imeOff.fallbackUsed)
        assertEquals(800, imeOff.x)

        // 4) 좌측 정렬 대칭 확인 -> marginPx=21
        val leftAlign = AnchorMath.anchorXResult(
            alignRight = false,
            anchorLeft = 200,
            anchorRight = 895,
            windowLeft = 0,
            windowRight = winW,
            screenWidth = winW,
            viewWidth = btnW,
            marginPx = marginPx,
            isBarContainer = true,
            windowHeight = 1469,
            fullScreenHeight = winH,
            useUnfoldedFullWidthRatio = true
        )
        assertFalse(leftAlign.fallbackUsed)
        assertEquals(marginPx, leftAlign.x)
    }
}
