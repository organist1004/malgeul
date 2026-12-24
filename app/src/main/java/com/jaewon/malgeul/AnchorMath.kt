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
}
