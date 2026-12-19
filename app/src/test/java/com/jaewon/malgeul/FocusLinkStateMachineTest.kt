package com.jaewon.malgeul

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 포커스 연동 상태 기계의 전이 검증 (v0.2.26, 1.0 과제 8).
 * 과제 명세 1~7의 판정 규칙을 그대로 옮긴 것이다.
 */
class FocusLinkStateMachineTest {

    private val showA = FocusLinkStateMachine.Action.ShowIcon("A")
    private val begin = FocusLinkStateMachine.Action.BeginPreparation
    private val abort = FocusLinkStateMachine.Action.AbortPreparation
    private val hide = FocusLinkStateMachine.Action.HideIcon

    @Test
    fun `포커스 진입 - 아이콘 표시와 준비 시작`() {
        val m = FocusLinkStateMachine()
        val actions = m.onFocusChanged("A")
        assertEquals(listOf(showA, begin), actions)
        assertEquals(FocusLinkStateMachine.State.PREPARING, m.state)
    }

    @Test
    fun `같은 필드 재통보 - 아무 일도 일어나지 않는다`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        assertTrue(m.onFocusChanged("A").isEmpty())
        assertEquals(FocusLinkStateMachine.State.PREPARING, m.state)
    }

    @Test
    fun `준비 중 포커스 상실 - 준비 중단과 숨김`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        val actions = m.onFocusChanged(null)
        assertEquals(listOf(abort, hide), actions)
        assertEquals(FocusLinkStateMachine.State.NO_FOCUS, m.state)
    }

    @Test
    fun `준비 중 다른 필드로 이동 - 옛 준비를 버리고 새 준비 시작`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        val actions = m.onFocusChanged("B")
        assertEquals(
            listOf(abort, FocusLinkStateMachine.Action.ShowIcon("B"), begin),
            actions
        )
        assertEquals(FocusLinkStateMachine.State.PREPARING, m.state)
        assertEquals("B", m.focusedFieldKey)
    }

    @Test
    fun `타이핑 가드와 타임아웃 - 중단 후 대기 상태, 같은 필드에서는 재준비 없음`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        val actions = m.onPreparationFailed()
        assertEquals(listOf(abort), actions)
        assertEquals(FocusLinkStateMachine.State.WAITING, m.state)
        // 같은 필드에 머무는 한 재통보가 와도 다시 준비하지 않는다.
        assertTrue(m.onFocusChanged("A").isEmpty())
        assertEquals(FocusLinkStateMachine.State.WAITING, m.state)
    }

    @Test
    fun `준비 정산 - 캡처 시작이면 ACTIVE, 아니면 WAITING`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        m.onPreparationSettledRecording()
        assertEquals(FocusLinkStateMachine.State.ACTIVE, m.state)

        val m2 = FocusLinkStateMachine()
        m2.onFocusChanged("A")
        assertTrue(m2.onPreparationEndedWithoutRecording().isEmpty())
        assertEquals(FocusLinkStateMachine.State.WAITING, m2.state)
    }

    @Test
    fun `녹음 중 포커스 상실 - 아이콘 유지, 세션 종료 후 숨김`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        m.onPreparationSettledRecording()
        assertTrue(m.onFocusChanged(null).isEmpty())
        assertEquals(FocusLinkStateMachine.State.ACTIVE, m.state)
        val actions = m.onSessionEnded()
        assertEquals(listOf(hide), actions)
        assertEquals(FocusLinkStateMachine.State.NO_FOCUS, m.state)
    }

    @Test
    fun `세션 종료 후 같은 필드 유지 - 재준비 억제, 나갔다 들어오면 다시 시작`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        m.onPreparationSettledRecording()
        assertTrue(m.onSessionEnded().isEmpty())
        assertEquals(FocusLinkStateMachine.State.WAITING, m.state)
        // 같은 필드 재통보로는 재시작하지 않는다.
        assertTrue(m.onFocusChanged("A").isEmpty())
        // 포커스가 나갔다 들어오면 다시 준비한다.
        assertEquals(listOf(hide), m.onFocusChanged(null))
        assertEquals(listOf(showA, begin), m.onFocusChanged("A"))
    }

    @Test
    fun `대기 상태에서 수동 시작 - 준비 상태로 전이`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        m.onPreparationEndedWithoutRecording()
        assertEquals(FocusLinkStateMachine.State.WAITING, m.state)
        m.onPreparationStarted()
        assertEquals(FocusLinkStateMachine.State.PREPARING, m.state)
        m.onPreparationSettledRecording()
        assertEquals(FocusLinkStateMachine.State.ACTIVE, m.state)
    }

    @Test
    fun `낡은 세션 종료 통지는 준비 중 상태를 되돌리지 않는다`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        // PREPARING에서의 sessionEnded는 무시돼야 한다.
        assertTrue(m.onSessionEnded().isEmpty())
        assertEquals(FocusLinkStateMachine.State.PREPARING, m.state)
    }

    @Test
    fun `reset - 전부 비우고 필요하면 숨김`() {
        val m = FocusLinkStateMachine()
        m.onFocusChanged("A")
        assertEquals(listOf(hide), m.reset())
        assertEquals(FocusLinkStateMachine.State.NO_FOCUS, m.state)
        assertTrue(m.reset().isEmpty())
    }
}
