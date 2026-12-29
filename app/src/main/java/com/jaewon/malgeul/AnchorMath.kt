package com.jaewon.malgeul

/**
 * 플로팅 아이콘 앵커 배치의 순수 계산 (v0.8.15).
 *
 * v0.8.13~v0.8.14의 앵커는 DictationAccessibilityService 안에 섞여 있어
 * 판정만 따로 검증할 수 없었다. v0.8.15에서 배치 결정을 이 객체로
 * 분리했다 — 안드로이드 의존성이 없어(좌표 원시값만 받는다) JVM 단위
 * 테스트로 경계값을 검증할 수 있다. 실제 표시·좌표 적용은 서비스가
 * 맡고, 이 객체는 "주어진 bounds로 어디에 둘 것인가"의 판정만 한다.
 *
 * 판정 규칙:
 * - 정상 bounds(높이가 화면 절반 이하): 버튼 아래쪽 끝이 입력 박스
 *   상단에서 [GAP_PX]만큼 위에 오게 한다. 위에 공간이 없으면(화면 맨
 *   위 필드) 입력 박스 하단 아래에 붙인다 — v0.8.13·v0.8.14의 확정
 *   사양 그대로다.
 * - 과대 bounds(높이가 화면 절반 초과): 앱이 필드가 아닌 거대한
 *   컨테이너를 보고한 것으로 본다. 채팅형 입력 바는 그 영역의 하단에
 *   붙어 있는 경우가 많으므로, 통째로 버리지 않고 bottom에서 입력 바
 *   높이를 뺀 지점을 바 상단으로 추정한다. 추정이 빗나가면 바를 덮을
 *   수 있어, 추정 상단에서 안전 여유까지 더 띄운다 — 이 경로의 버튼은
 *   실제 바 상단보다 아래로 내려가는 일이 없다(바 높이가 추정보다
 *   큰 경우에도 안전 여유가 흡수한다).
 * - 폴백(분리 대기): bounds 자체가 없을 때의 자리. 기준 하단(키보드
 *   상단, 없으면 포커스 창의 하단, 그것도 없으면 화면 하단)에서 입력
 *   바 추정 높이만큼 위로 띄운다. v0.8.14까지의 폴백은 기준 하단에
 *   바짝 붙어 채팅 앱의 입력 바(전송·마이크 버튼)를 그대로 덮었다 —
 *   폴백에서조차 앱 버튼을 덮지 않는 것이 v0.8.15의 교정이다.
 */
object AnchorMath {

    /** 버튼과 입력 박스 사이에 두는 간격 (px). */
    const val GAP_PX = 8

    /**
     * 추정 경로에서 입력 바 높이로 가정하는 값 (dp). 일반적인 채팅
     * 입력 바(한 줄 입력 + 버튼 행)의 높이를 약간 여유 있게 잡은 값.
     */
    const val ESTIMATED_BAR_HEIGHT_DP = 64f

    /**
     * 추정·폴백 경로의 안전 여유 (dp). 추정 상단이 실제 바 상단보다
     * 아래로 빗나가는 경우(여러 줄로 자란 입력창 등)를 이 여유가
     * 흡수한다.
     */
    const val ESTIMATE_SAFETY_DP = 16f

    enum class BoundsKind { EMPTY, NORMAL, OVERSIZED }

    enum class Mode { ABOVE, BELOW, ABOVE_ESTIMATE }

    /**
     * 앵커 배치 결정. [y]는 오버레이 창의 최종 y(적용 전 clamp는
     * 서비스 몫), [estimatedBarTop]은 추정 경로에서 가정한 입력 바
     * 상단 — 진단 표시용으로만 쓴다.
     */
    data class Decision(val mode: Mode, val y: Int, val estimatedBarTop: Int?)

    /** bounds를 비어 있음/정상/과대로 분류한다. 과대 기준은 화면 높이의 절반. */
    fun classify(width: Int, height: Int, screenHeight: Int): BoundsKind {
        if (width <= 0 || height <= 0) return BoundsKind.EMPTY
        return if (height > screenHeight / 2) BoundsKind.OVERSIZED else BoundsKind.NORMAL
    }

    /**
     * 주어진 bounds로 앵커 배치를 결정한다. 빈 bounds면 null.
     * [keyboardTop]은 과대 bounds의 추정에서만 쓴다 — 키보드가 열려
     * 있으면 입력 바의 하단은 키보드 상단을 넘을 수 없으므로, 보고된
     * bottom이 그보다 아래(창이 줄지 않는 앱)여도 추정의 기준 하단을
     * 키보드 상단으로 당긴다.
     * [fieldTop]도 과대 bounds의 추정에서만 쓴다 (v0.8.17, 설화씨
     * 소스 검토 반영) — 바 컨테이너가 실측된 경우 그 안의 입력 필드
     * 상단은 실측값이라, 고정 높이 추정이 그보다 아래로 내려가면
     * (컨테이너 하단이 필드보다 훨씬 아래까지 뻗은 경우) 추정 상단을
     * 필드 상단으로 당긴다. 바는 필드를 포함하므로 실제 바 상단은
     * 필드 상단보다 아래일 수 없고, 이 당김은 추정 쪽이 실측과
     * 모순될 때만 동작한다.
     */
    fun anchorDecision(
        top: Int,
        bottom: Int,
        width: Int,
        height: Int,
        viewHeight: Int,
        screenHeight: Int,
        density: Float,
        keyboardTop: Int?,
        fieldTop: Int? = null
    ): Decision? {
        return when (classify(width, height, screenHeight)) {
            BoundsKind.EMPTY -> null
            BoundsKind.NORMAL -> {
                val aboveY = top - GAP_PX - viewHeight
                if (aboveY >= 0) {
                    Decision(Mode.ABOVE, aboveY, null)
                } else {
                    // 위에 공간이 없다 — 입력 박스 바로 아래에 붙인다 (v0.8.14).
                    Decision(Mode.BELOW, bottom + GAP_PX, null)
                }
            }
            BoundsKind.OVERSIZED -> {
                val effectiveBottom =
                    if (keyboardTop != null) minOf(bottom, keyboardTop) else bottom
                val estimatedBarTop = effectiveBottom -
                    ((ESTIMATED_BAR_HEIGHT_DP + ESTIMATE_SAFETY_DP) * density).toInt()
                // 실측 상단 우선: 고정 추정이 실측 필드 상단보다 아래면
                // 필드 상단으로 당긴다 (v0.8.17).
                val barTop =
                    if (fieldTop != null) minOf(estimatedBarTop, fieldTop)
                    else estimatedBarTop
                val y = (barTop - GAP_PX - viewHeight).coerceAtLeast(0)
                Decision(Mode.ABOVE_ESTIMATE, y, barTop)
            }
        }
    }

    /**
     * 폴백(분리 대기) 자리의 y. 기준 하단은 키보드 상단 → 포커스 창의
     * 하단 → 화면 하단 순으로 잡고, 입력 바가 있을 것으로 추정되는
     * 띠(추정 바 높이 + 안전 여유)를 건너뛰어 그 위에 버튼을 둔다.
     */
    fun fallbackY(
        keyboardTop: Int?,
        windowBottom: Int?,
        screenHeight: Int,
        viewHeight: Int,
        density: Float
    ): Int {
        val refBottom = keyboardTop ?: windowBottom ?: screenHeight
        val barBand =
            ((ESTIMATED_BAR_HEIGHT_DP + ESTIMATE_SAFETY_DP) * density).toInt()
        return (refBottom - barBand - GAP_PX - viewHeight).coerceAtLeast(0)
    }

    /**
     * 버튼 아래쪽 끝의 목표값에서 창 y를 역산한다 (v0.8.16).
     * [buttonBottomInset]은 창 상단에서 버튼 아래쪽 끝까지의 거리
     * (창 안 버튼 오프셋 + 버튼 높이)다. v0.8.15까지는 창 높이만으로
     * 버튼 하단을 단정했는데, 실측(뮤즈·카톡·메시지 세 앱 모두 링
     * 중심이 bar.top에 걸림)으로는 적용한 y와 실제 버튼 위치 사이에
     * 일정하지 않은 오차가 남았다. v0.8.16의 배치는 창이 아니라 버튼
     * 자체의 아래쪽 끝을 기준으로 삼고, 적용 뒤 실측으로 보정한다.
     */
    fun windowYForButtonBottom(targetButtonBottom: Int, buttonBottomInset: Int): Int =
        targetButtonBottom - buttonBottomInset

    /** 창 y와 버튼 하단 인셋으로, 의도한 버튼 아래쪽 끝을 구한다. */
    fun buttonBottomForWindowY(windowY: Int, buttonBottomInset: Int): Int =
        windowY + buttonBottomInset

    /**
     * 적용 후 실측 보정량 (v0.8.16). 버튼의 실제 아래쪽 끝
     * (getLocationOnScreen + 버튼 높이)이 목표보다 아래면 음수(창을
     * 위로), 위면 양수(창을 아래로)를 돌려준다. 서비스는 이 값을
     * params.y에 더해 다시 적용한다 — 오차의 원인(앱 창 프레임 원점
     * 차이 등)이 무엇이든 실측 기준으로 닫는 폐루프다.
     */
    fun correctionDelta(targetButtonBottom: Int, actualButtonBottom: Int): Int =
        targetButtonBottom - actualButtonBottom

    /**
     * 가로(X) 앵커 좌표를 계산한다 (v0.9.1, 보드 82행 폴드 펼침 결함 수정).
     *
     * 배경: v0.9.0까지는 AccessibilityService의 WindowManager.currentWindowMetrics
     * 너비(screenWidth)만 믿고 오른쪽 끝을 계산했다. 갤럭시 Z 폴드6처럼 접힘
     * (약 968px) → 펼침(약 1856px) 전환 시 서비스 컨텍스트의 WindowMetrics가
     * 접힌 화면 너비로 잠시 고착되거나 분할화면 창 너비와 다르면, 아이콘이
     * 펼친 입력창의 가운데(968/1856 ≈ 52%)에 뜨는 결함이 발생했다.
     *
     * 우선순위 (getBoundsInScreen 화면 절대좌표 기준):
     * 1) 유효한 입력 바/필드 bounds (anchorRight > anchorLeft)
     * 2) 유효한 포커스 창 bounds (windowRight > windowLeft)
     * 3) 화면 너비 폴백 (0..screenWidth)
     *
     * 클램프 상한은 [effectiveScreenWidth]로 계산해, 구형 currentWindowMetrics
     * 값이 실제 펼친 입력창/창 right보다 작아도 가운데로 되돌려 자르지 않는다.
     */
    /** [anchorXResult]의 결과 — 계산된 X 좌표와 창 edge 폴백 여부를 함께 반환한다 (v0.9.9). */
    data class AnchorXResult(val x: Int, val fallbackUsed: Boolean)

    /** 기종 독립 접힘/좁은 창 판정 화면비 상한 (width / height, v0.9.13 보드 82행). */
    const val FOLDED_ASPECT_RATIO_MAX = 0.68f

    /**
     * 화면 너비 대비 앵커 버튼 상대 크기 비율 계산 (v0.9.14 보드 138행 18:23 정정).
     * 버튼 픽셀 크기가 고정이라 접은 화면(~15%)·펼친 화면(~7%)에서 비율이 달라진다.
     */
    fun buttonWidthRatio(viewWidth: Int, fullScreenWidth: Int): Float {
        if (viewWidth <= 0 || fullScreenWidth <= 0) return 0f
        return viewWidth.toFloat() / fullScreenWidth.toFloat()
    }

    /**
     * 펼친 화면(대화면) 버튼 상대 크기 기준 전체 너비 앵커 X 좌표 계산 (v0.9.14 보드 138행 18:23 정정).
     *
     * 기존 2%/98% 고정 비율 지시는 폐기하고, 버튼 상대 너비의 절반 + 여유분(marginPx)으로
     * 중심점을 산정한다:
     * - 좌측 정렬: centerX = fullLeft + marginPx + viewWidth/2 (leftX = fullLeft + marginPx)
     * - 우측 정렬: centerX = fullRight - marginPx - viewWidth/2 (leftX = fullRight - marginPx - viewWidth)
     * 화면 밖 클램프로 양 끝에 잘리지 않고 자연스럽게 붙도록 보장한다.
     */
    fun unfoldedButtonRelativeAnchorX(
        alignRight: Boolean,
        windowLeft: Int?,
        windowRight: Int?,
        screenWidth: Int,
        viewWidth: Int,
        marginPx: Int
    ): Int {
        val validWindow = windowLeft != null && windowRight != null && windowRight > windowLeft
        val fullLeft = if (validWindow) windowLeft!! else 0
        val fullRight = if (validWindow) windowRight!! else screenWidth
        val effScreenW = effectiveScreenWidth(screenWidth, if (validWindow) fullRight else null, null)
        val safeMargin = marginPx.coerceAtLeast(0)
        val halfBtn = viewWidth / 2f
        val centerX = if (alignRight) {
            fullRight - safeMargin - halfBtn
        } else {
            fullLeft + safeMargin + halfBtn
        }
        val rawX = Math.round(centerX - halfBtn)
        return clampX(rawX, viewWidth, effScreenW)
    }

    /** 레거시 폴백용 너비 상한 (height 정보가 없을 때만 사용). */
    const val NARROW_WINDOW_MAX_PX = 1200

    /**
     * 기종 독립 폼(접힌 커버/좁은 창 vs 펼친 대화면) 판정 (v0.9.13, 보드 82행).
     *
     * 배경: Fold8 커버 화면에서 winW=1119는 folded, 1243/1248은 unfolded로 흔들렸다.
     * 절대 px(1200) 대신 화면비(width / maxOf(windowHeight, fullScreenHeight))로 판정한다.
     * 예: Fold6 커버(968x2376)=0.41, Fold6 펼침(1856x2160)=0.86,
     *     Fold8 커버(1119~1248 x ~2520)=0.44~0.50, Fold8 펼침(~2448 x ~2200)=1.11.
     */
    fun isNarrowForm(
        windowWidthPx: Int,
        windowHeightPx: Int,
        fullScreenHeightPx: Int = 0
    ): Boolean {
        if (windowWidthPx <= 0) return false
        val refHeight = maxOf(windowHeightPx, fullScreenHeightPx)
        if (refHeight <= 0) return windowWidthPx <= NARROW_WINDOW_MAX_PX
        return windowWidthPx.toFloat() / refHeight.toFloat() < FOLDED_ASPECT_RATIO_MAX
    }

    /** 앵커 수직 띠 확장용 경량 사각형 (Android Rect 비의존, 단위 테스트 가능, v0.9.13). */
    data class RectBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = right - left
        val height: Int get() = bottom - top
    }

    /** 후보 노드가 입력 필드(EditText)와 같은 수직 띠에 있는지 판정 (v0.9.13). */
    fun isInSameVerticalBand(
        fieldTop: Int,
        fieldBottom: Int,
        candTop: Int,
        candBottom: Int,
        verticalTolerancePx: Int,
        maxBandHeightPx: Int
    ): Boolean {
        val candH = candBottom - candTop
        if (candH <= 0 || candH > maxBandHeightPx) return false
        return candTop <= fieldBottom + verticalTolerancePx &&
            candBottom >= fieldTop - verticalTolerancePx
    }

    /**
     * 제미나이 입력 필드(EditText) 오른쪽 같은 수직 띠의 형제/인접 버튼 노드(마이크·Live 등)를
     * 연쇄 흡수해 실제 입력 캡슐의 우측 끝을 구한다 (v0.9.13, 보드 82행).
     *
     * Fold8 펼침 실측:
     * EditText=[457,1651][1885,1756] 뒤에 mic(≈1954)·Live(≈2134)가 배치되어
     * 조상 탐색만으로는 d0 ScrollView → d1 FrameLayout 전체 화면으로 점프해 실패했다.
     */
    fun expandBandRightEdge(
        fieldLeft: Int,
        fieldTop: Int,
        fieldRight: Int,
        fieldBottom: Int,
        candidates: List<RectBox>,
        maxHorizontalGapPx: Int,
        verticalTolerancePx: Int,
        maxBandHeightPx: Int,
        maxCandidateWidthPx: Int = Int.MAX_VALUE
    ): RectBox {
        var expandedLeft = fieldLeft
        var expandedTop = fieldTop
        var expandedRight = fieldRight
        var expandedBottom = fieldBottom

        val eligible = candidates
            .filter { c ->
                c.width in 1..maxCandidateWidthPx &&
                    c.right > fieldRight &&
                    isInSameVerticalBand(
                        fieldTop = fieldTop,
                        fieldBottom = fieldBottom,
                        candTop = c.top,
                        candBottom = c.bottom,
                        verticalTolerancePx = verticalTolerancePx,
                        maxBandHeightPx = maxBandHeightPx
                    )
            }
            .sortedBy { it.left }

        for (c in eligible) {
            val gap = c.left - expandedRight
            if (gap <= maxHorizontalGapPx) {
                if (c.right > expandedRight) expandedRight = c.right
                if (c.top < expandedTop) expandedTop = c.top
                if (c.bottom > expandedBottom) expandedBottom = c.bottom
            }
        }
        return RectBox(expandedLeft, expandedTop, expandedRight, expandedBottom)
    }

    fun anchorX(
        alignRight: Boolean,
        anchorLeft: Int?,
        anchorRight: Int?,
        windowLeft: Int?,
        windowRight: Int?,
        screenWidth: Int,
        viewWidth: Int,
        marginPx: Int,
        isBarContainer: Boolean = false
    ): Int = anchorXResult(
        alignRight = alignRight,
        anchorLeft = anchorLeft,
        anchorRight = anchorRight,
        windowLeft = windowLeft,
        windowRight = windowRight,
        screenWidth = screenWidth,
        viewWidth = viewWidth,
        marginPx = marginPx,
        isBarContainer = isBarContainer
    ).x

    fun anchorXResult(
        alignRight: Boolean,
        anchorLeft: Int?,
        anchorRight: Int?,
        windowLeft: Int?,
        windowRight: Int?,
        screenWidth: Int,
        viewWidth: Int,
        marginPx: Int,
        isBarContainer: Boolean = false,
        windowHeight: Int = 0,
        fullScreenHeight: Int = 0,
        useUnfoldedFullWidthRatio: Boolean = false
    ): AnchorXResult {
        val validAnchor = anchorLeft != null && anchorRight != null && anchorRight > anchorLeft
        val validWindow = windowLeft != null && windowRight != null && windowRight > windowLeft
        val isNarrowWindow = validWindow && isNarrowForm(
            windowWidthPx = windowRight!! - windowLeft!!,
            windowHeightPx = windowHeight,
            fullScreenHeightPx = fullScreenHeight
        )
        // v0.9.15 (Fold6 실기기 로그 수정): 펼친/접힌 구분 없이 전체 화면 너비 + 버튼 상대 크기 기준 끝 정렬 공통 적용
        if (useUnfoldedFullWidthRatio) {
            return AnchorXResult(
                x = unfoldedButtonRelativeAnchorX(
                    alignRight = alignRight,
                    windowLeft = windowLeft,
                    windowRight = windowRight,
                    screenWidth = screenWidth,
                    viewWidth = viewWidth,
                    marginPx = marginPx
                ),
                fallbackUsed = false
            )
        }

        // 비대칭 하위 입력란 가드:
        // - v0.9.9 (보드 82행 v0.9.8 Gemini 접힌 화면 키보드 올림/내림 양쪽 수정):
        //   좁은 화면(winW <= 1200px, 예: Fold6 접힘 ~968px)의 실제 입력 캡슐은 좌우 여백이
        //   약 4~5%인 풀-폭 캡슐이다. 따라서 우측 여백이 12%를 초과(좌우 모두 비어 있지 않은
        //   정상 중앙 캡슐이 아닌 부분 래퍼/EditText)하면 isBarContainer 여부와 무관하게
        //   창 우측 끝(windowRight)으로 폴백해 파란 Live 버튼 위에 일관되게 안착시킨다.
        // - 대화면(winW > 1200px, 예: Fold6 펼침 ~1856px): v0.9.8 정상화 동작을 100% 유지.
        val useWindowForAsymmetricRight = validAnchor && validWindow && run {
            val winW = (windowRight!! - windowLeft!!).toFloat()
            val leftGap = anchorLeft!! - windowLeft!!
            val rightGap = windowRight!! - anchorRight!!
            if (isNarrowWindow) {
                rightGap > winW * 0.12f
            } else if (!isBarContainer) {
                rightGap > winW * 0.20f && leftGap <= winW * 0.20f && leftGap < rightGap * 0.75f
            } else {
                rightGap > winW * 0.20f && leftGap <= winW * 0.10f && leftGap < rightGap * 0.50f
            }
        }
        val useWindowForAsymmetricLeft = validAnchor && validWindow && run {
            val winW = (windowRight!! - windowLeft!!).toFloat()
            val leftGap = anchorLeft!! - windowLeft!!
            val rightGap = windowRight!! - anchorRight!!
            if (isNarrowWindow) {
                leftGap > winW * 0.12f && rightGap <= winW * 0.20f
            } else if (!isBarContainer) {
                leftGap > winW * 0.20f && rightGap <= winW * 0.20f && rightGap < leftGap * 0.75f
            } else {
                leftGap > winW * 0.20f && rightGap <= winW * 0.10f && rightGap < leftGap * 0.50f
            }
        }
        val fallbackUsed = (alignRight && (!validAnchor || useWindowForAsymmetricRight)) ||
            (!alignRight && (!validAnchor || useWindowForAsymmetricLeft))
        val refLeft = when {
            validAnchor && !useWindowForAsymmetricLeft -> anchorLeft!!
            validWindow -> windowLeft!!
            else -> 0
        }
        val refRight = when {
            validAnchor && !useWindowForAsymmetricRight -> anchorRight!!
            validWindow -> windowRight!!
            else -> screenWidth
        }
        val rawX = if (alignRight) {
            refRight - marginPx - viewWidth
        } else {
            refLeft + marginPx
        }
        val effectiveWidth = effectiveScreenWidth(screenWidth, windowRight, anchorRight)
        return AnchorXResult(clampX(rawX, viewWidth, effectiveWidth), fallbackUsed)
    }


    /**
     * computeBarBounds()가 유효한 바 컨테이너(prev)를 이미 확보한 상태에서
     * 상위 조상(candidate)을 '창 전체 폭의 외곽 정렬 래퍼'로 보고 건너뛸지 판정한다 (v0.9.6).
     *
     * 배경 (보드 82행 Fold6 펼친 화면 Image-20BC47C7.png 실측):
     * v0.9.5에서는 prev != null일 때 node.childCount <= 1이거나 좌우 동시 확장이
     * 100dp를 넘기만 하면 무조건 건너뛰었다. 그 결과 Compose 계층에서 실제 중앙 정렬
     * 입력 캡슐([+]~[Live], 약 12.5%~87.5%)이 childCount == 1인 래퍼이거나
     * 내부 EditText/부분 래퍼(~73%) 대비 좌우 100dp 이상 넓을 때 실제 캡슐까지 걸러내어
     * 버튼이 ~73% 지점에 멈추는 오류가 발생했다.
     *
     * 판정 규칙:
     * - 조상(candidate)이 창 좌우 끝까지 뻗은 전체 폭 래퍼가 아니면(좌우 여백이 있는
     *   중앙 정렬 캡슐 자체) 건너뛰지 않는다.
     * - 조상이 창 좌우 끝까지 뻗었을 때만, prev가 이미 양쪽 모두 창 너비 8% 이상
     *   안쪽의 중앙 정렬 캡슐이면서 단일 자식 래퍼(childCount <= 1)이거나 양쪽 모두
     *   확장되면 건너뛴다.
     * - 그 외에는 창 전체 폭을 감싸며 좌우 모두 maxDualSideExpandPx를 초과 확장되는
     *   거대 외곽 래퍼(사이드바 + 본문 등)만 건너뛴다.
     */
    fun isOuterCenteringWrapper(
        prevLeft: Int,
        prevRight: Int,
        candidateLeft: Int,
        candidateRight: Int,
        candidateChildCount: Int,
        windowLeft: Int?,
        windowRight: Int?,
        maxDualSideExpandPx: Int
    ): Boolean {
        val leftExpand = prevLeft - candidateLeft
        val rightExpand = candidateRight - prevRight
        val expandsBothSides = leftExpand > 0 && rightExpand > 0

        val validWindow = windowLeft != null && windowRight != null && windowRight > windowLeft
        if (!validWindow) {
            return leftExpand > maxDualSideExpandPx && rightExpand > maxDualSideExpandPx
        }

        val winLeft = windowLeft!!
        val winRight = windowRight!!
        val winW = (winRight - winLeft).toFloat()
        val edgeTol = (winW * 0.04f).toInt().coerceAtLeast(1)
        val centerMarginMin = (winW * 0.08f).toInt().coerceAtLeast(1)

        val candidateTouchesBothWindowEdges =
            candidateLeft <= winLeft + edgeTol && candidateRight >= winRight - edgeTol
        if (!candidateTouchesBothWindowEdges) return false

        val prevIsCenteredCapsule =
            (prevLeft - winLeft) >= centerMarginMin && (winRight - prevRight) >= centerMarginMin
        if (prevIsCenteredCapsule && (candidateChildCount <= 1 || expandsBothSides)) {
            return true
        }

        return leftExpand > maxDualSideExpandPx && rightExpand > maxDualSideExpandPx
    }


    /**
     * 진행 중인 키보드 하강 재확정 시퀀스(imeDropSettle, v0.9.8)를
     * 후속 창 이벤트에서 취소해야 하는지 판정한다.
     *
     * 배경 (보드 82행 v0.9.7 회귀):
     * v0.9.7에서는 하강 첫 이벤트(prevKbTop!=null, nowKbTop=null)에서 320ms 예약을 걸어 두고도,
     * 직후 들어오는 후속 TYPE_WINDOWS_CHANGED(prevKbTop=null, nowKbTop=null)에서
     * 무조건 removeCallbacks()로 취소해 애니메이션 종료 시점 재확정이 누락될 수 있었다.
     * 키보드가 다시 상승하거나 새 하강 시퀀스로 교체될 때만 기존 예약을 취소한다.
     */
    fun shouldCancelImeDropSettle(
        isImeRising: Boolean,
        isImeDropping: Boolean
    ): Boolean = isImeRising || isImeDropping


    /** Gemini 호스트 패키지 여부 판별 (v0.9.11: googlequicksearchbox / bard 통합 매칭). */
    fun isGeminiPackage(packageName: String?): Boolean {
        val pkg = packageName?.lowercase() ?: return false
        return pkg == "com.google.android.googlequicksearchbox" || pkg.contains("bard")
    }

    /**
     * 상위 컨테이너(candidate)가 입력 필드(field)를 감싸는 입력 바/캡슐 후보인지 판정한다 (v0.9.11).
     *
     * 배경 (보드 82행 Fold6 SM-F956W 실기기 trace):
     * com.google.android.googlequicksearchbox 접힌 화면(winW=968)에서 field=[253,2179][610,2284]
     * (키보드 ON: 200..663)에 대해 항상 isBar=false, source=field로 떨어졌다.
     * Compose/Fragment 패딩·반올림 오차(수 px)를 verticalTolerancePx로 흡수하고,
     * Gemini 호스트에서는 maxBarHeight를 넉넉히(max(fieldH*3, 128dp)) 허용하며 탐색 깊이를
     * 8→12로 확장한다.
     */
    fun enclosesFieldForBar(
        fieldLeft: Int,
        fieldTop: Int,
        fieldRight: Int,
        fieldBottom: Int,
        candLeft: Int,
        candTop: Int,
        candRight: Int,
        candBottom: Int,
        minRightExtendPx: Int,
        maxBarHeightPx: Int,
        verticalTolerancePx: Int = 0
    ): Boolean {
        val candH = candBottom - candTop
        if (candRight <= candLeft || candH <= 0) return false
        return (candRight - fieldRight) >= minRightExtendPx &&
            candH <= maxBarHeightPx &&
            candTop <= fieldTop + verticalTolerancePx &&
            candBottom >= fieldBottom - verticalTolerancePx &&
            candLeft <= fieldLeft + verticalTolerancePx
    }

    /** 구형 WindowMetrics가 실제 창/입력창 right보다 작을 때 실제 폭을 유지한다 (v0.9.1). */
    fun effectiveScreenWidth(
        metricsWidth: Int,
        windowRight: Int? = null,
        anchorRight: Int? = null
    ): Int {
        val win = if (windowRight != null && windowRight > 0) windowRight else 0
        val anc = if (anchorRight != null && anchorRight > 0) anchorRight else 0
        return maxOf(metricsWidth.coerceAtLeast(0), win, anc)
    }

    /** 화면/창 폭 기준 안전한 가로 클램프 (v0.9.1). */
    fun clampX(x: Int, viewWidth: Int, screenWidth: Int): Int {
        val maxX = (screenWidth - viewWidth).coerceAtLeast(0)
        return x.coerceIn(0, maxX)
    }
}
