package com.jaewon.malgeul

/**
 * 포커스 연동 표시·자동 준비의 순수 판정 상태 기계 (v0.2.26, 1.0 과제 8).
 *
 * 말글 아이콘은 상시 표시하지 않는다. 편집 가능한 텍스트 필드에 포커스가
 * 들어오면 아이콘을 띄우고 오디오 경로 예열만 한다 (v0.2.39부터
 * 자동 녹음 시작은 없다 — 녹음은 아이콘을 눌렀을 때만 시작된다). 이 클래스는 그 흐름의 판정만 맡는
 * 순수 로직이다 — 실제 표시·게이트 실행은 DictationAccessibilityService가
 * 반환된 [Action]들을 실행하면서 한다. 안드로이드 의존성이 없어 JVM
 * 단위 테스트로 전이를 검증할 수 있다.
 *
 * 상태:
 * - [State.NO_FOCUS]: 포커스된 편집 필드가 없다. 아이콘 숨김.
 * - [State.PREPARING]: 필드에 포커스가 있고 준비 게이트가 진행 중이다.
 * - [State.WAITING]: 필드에 포커스가 있고 아이콘은 보이지만 준비는 돌지
 *   않는다. 세션 종료·준비 중단·타임아웃 뒤에 들어오는 상태로, 같은
 *   필드에 머무는 한 자동으로 다시 준비하지 않는다(재준비 억제).
 * - [State.ACTIVE]: 준비가 실제 캡처(녹음)로 이어진 뒤부터 세션(전사·
 *   삽입 포함)이 끝날 때까지. 이 동안에는 포커스가 빠져도 아이콘을
 *   유지한다.
 *
 * 전이는 전부 서비스가 읽은 사실(포커스 키, 게이트 정산, 세션 종료)을
 * 이벤트로 넣는 방식으로만 일어난다. 낡은 이벤트(예: 이미 끝난 준비의
 * 정산 통지)는 현재 상태에서 의미가 없으면 무시한다.
 */
class FocusLinkStateMachine {

    enum class State { NO_FOCUS, PREPARING, WAITING, ACTIVE }

    sealed interface Action {
        /** 아이콘을 표시한다 (위치는 서비스가 현재 필드 bounds로 정한다). */
        data class ShowIcon(val fieldKey: String) : Action

        /** 아이콘을 숨긴다. */
        object HideIcon : Action

        /** 오디오 경로 예열을 시작한다 (녹음 시작은 아니다). */
        object BeginPreparation : Action

        /** 진행 중인 준비 게이트를 중단하고 오디오 경로를 해제한다. */
        object AbortPreparation : Action
    }

    var state: State = State.NO_FOCUS
        private set

    /** 지금 포커스가 있는 필드의 키. 없으면 null. ACTIVE 중에도 갱신만 해 두어 세션 종료 시 판정에 쓴다. */
    var focusedFieldKey: String? = null
        private set

    /**
     * 포커스 위치가 바뀌었음을 알린다. [newKey]가 null이면 포커스가
     * 편집 필드에서 빠져나간 것이다. 같은 키의 재통보는 아무 전이도
     * 일으키지 않는다 — 세션 종료 뒤 같은 필드에 머물 때의 재준비
     * 억제가 이 규칙으로 성립한다.
     */
    fun onFocusChanged(newKey: String?): List<Action> {
        if (state == State.ACTIVE) {
            // 녹음·세션 진행 중에는 표시를 건드리지 않고, 끝날 때 쓸
            // 현재 포커스만 기억해 둔다.
            focusedFieldKey = newKey
            return emptyList()
        }
        if (newKey == focusedFieldKey) return emptyList()
        if (newKey == null) {
            focusedFieldKey = null
            return when (state) {
                State.PREPARING -> {
                    state = State.NO_FOCUS
                    listOf(Action.AbortPreparation, Action.HideIcon)
                }
                State.WAITING -> {
                    state = State.NO_FOCUS
                    listOf(Action.HideIcon)
                }
                else -> emptyList()
            }
        }
        // 새 필드에 포커스가 들어왔다.
        val wasPreparing = state == State.PREPARING
        focusedFieldKey = newKey
        state = State.PREPARING
        return if (wasPreparing) {
            // 준비 중에 다른 필드로 옮겨 갔다 — 옛 준비를 버리고 새 필드로 다시 시작한다.
            listOf(Action.AbortPreparation, Action.ShowIcon(newKey), Action.BeginPreparation)
        } else {
            listOf(Action.ShowIcon(newKey), Action.BeginPreparation)
        }
    }

    /**
     * 사용자가 아이콘을 탭해 수동으로 시작 경로를 탔다. 시작 자체는
     * 서비스의 기존 경로가 수행하고, 기계는 준비 상태로만 옮겨 둔다
     * (포커스가 없는 동안의 탭 레이스도 같은 전이로 받는다).
     */
    fun onPreparationStarted(): List<Action> {
        if (state == State.WAITING || state == State.NO_FOCUS) {
            state = State.PREPARING
        }
        return emptyList()
    }

    /** 준비 게이트가 실제 캡처 시작까지 이어졌다. */
    fun onPreparationSettledRecording(): List<Action> {
        if (state == State.PREPARING) {
            state = State.ACTIVE
        }
        return emptyList()
    }

    /**
     * 준비 게이트가 캡처 없이 끝났다(사용자 취소·게이트 실패 등).
     * 중단 자체는 이미 서비스 쪽에서 처리된 뒤의 정산 통지이므로
     * 추가 액션은 없다 — 상태만 대기/무포커스로 내린다.
     */
    fun onPreparationEndedWithoutRecording(): List<Action> {
        if (state != State.PREPARING) return emptyList()
        return if (focusedFieldKey != null) {
            state = State.WAITING
            emptyList()
        } else {
            state = State.NO_FOCUS
            listOf(Action.HideIcon)
        }
    }

    /**
     * 준비를 지금 중단해야 한다(타이핑 가드·준비 타임아웃). 아직
     * 게이트가 돌고 있는 경우에만 중단 액션을 낸다.
     */
    fun onPreparationFailed(): List<Action> {
        if (state != State.PREPARING) return emptyList()
        return if (focusedFieldKey != null) {
            state = State.WAITING
            listOf(Action.AbortPreparation)
        } else {
            state = State.NO_FOCUS
            listOf(Action.AbortPreparation, Action.HideIcon)
        }
    }

    /**
     * 한 세션(녹음→전사→삽입)이 끝났다. 포커스가 남아 있으면 아이콘만
     * 유지한 대기 상태로 가고(자동 재준비 없음), 포커스가 없으면 숨긴다.
     * ACTIVE가 아닌 상태에서의 통지는 낡은 세션의 것이므로 무시한다 —
     * 새 세션이 이미 준비 중인데 옛 세션 종료가 상태를 되돌리면 안 된다.
     */
    fun onSessionEnded(): List<Action> {
        if (state != State.ACTIVE) return emptyList()
        return if (focusedFieldKey != null) {
            state = State.WAITING
            emptyList()
        } else {
            state = State.NO_FOCUS
            listOf(Action.HideIcon)
        }
    }

    /** 오버레이가 내려가거나 서비스가 종료될 때 전부 비운다. */
    fun reset(): List<Action> {
        val wasVisible = state != State.NO_FOCUS
        state = State.NO_FOCUS
        focusedFieldKey = null
        return if (wasVisible) listOf(Action.HideIcon) else emptyList()
    }
}
