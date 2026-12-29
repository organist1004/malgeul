package com.jaewon.malgeul

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 앵커 진단 누적 로그 단위 테스트 (v0912, 보드 137행).
 * 메서드 이름에 마침표(.)를 절대 사용하지 않는다.
 */
class AnchorDiagnosticsLogTest {

    private fun sampleDecision(
        index: Int,
        pkg: String = "com.google.android.googlequicksearchbox",
        form: String = "folded",
        post: String? = null
    ) = AnchorDiagnosticsLog.DecisionEntry(
        timestamp = "2026-12-28 13:30:%02d".format(index % 60),
        packageName = pkg,
        form = form,
        fieldText = "android.widget.EditText [253,2179][610,2284]",
        barText = "android.widget.EditText [253,2179][610,2284]",
        sourceText = "field [253,2179][610,2284]",
        verdict = "accepted",
        modeText = "above",
        computedX = 800,
        computedY = 2024,
        isBar = false,
        fallback = true,
        viewText = "147x147 btnInset=147 btnH=147 targetBtnBottom=2171",
        postText = post,
        parents = listOf("d0 FrameLayout [0,2150][968,2310] cc=3")
    )

    @Test
    fun `trace 링 버퍼 50건 유지 및 오래된 항목 밀어내기(v0912)`() {
        val log = AnchorDiagnosticsLog()
        for (i in 1..65) {
            log.appendTrace("13:30:00.%03d".format(i), "form=folded idx=$i")
        }
        assertEquals(50, log.traceCount())
        val out = log.render()
        assertFalse(out.contains("idx=15\n"))
        assertFalse(out.contains("idx=15 "))
        assertTrue(out.contains("idx=16"))
        assertTrue(out.contains("idx=65"))
        assertTrue(out.contains("trace (recent 50):"))
    }

    @Test
    fun `trace 줄에 실제 렌더링 위치 post 병기(v0912)`() {
        val log = AnchorDiagnosticsLog()
        log.appendTrace("13:30:01.000", "pkg=com.google.android.googlequicksearchbox form=folded chosenAnchorX=800")
        log.attachPostToLatestTrace("post=(800,2024) btnBottom=2171")
        val out = log.render()
        assertTrue(out.contains("chosenAnchorX=800 post=(800,2024) btnBottom=2171"))
    }

    @Test
    fun `여러 앱 패키지 판정 상세 50건 누적 및 오래된 건 제거(v0912)`() {
        val log = AnchorDiagnosticsLog()
        val pkgs = listOf(
            "com.google.android.googlequicksearchbox",
            "com.kakao.talk",
            "com.samsung.android.messaging"
        )
        for (i in 1..60) {
            val pkg = pkgs[i % pkgs.size]
            log.recordDecision(sampleDecision(i, pkg = pkg, form = if (i % 2 == 0) "folded" else "unfolded"))
            log.updateLatestDecisionPost("win=(800,2024) btn=(800,2024) btnBottom=${2100 + i} delta=0 tries=0")
        }
        assertEquals(50, log.decisionCount())
        val out = log.render()
        assertTrue(out.contains("decisions (recent 50):"))
        assertTrue(out.contains("com.google.android.googlequicksearchbox"))
        assertTrue(out.contains("com.kakao.talk"))
        assertTrue(out.contains("com.samsung.android.messaging"))
        assertFalse(out.contains("btnBottom=2110"))
        assertTrue(out.contains("btnBottom=2111"))
        assertTrue(out.contains("btnBottom=2160"))
    }

    @Test
    fun `총 문자 수 상한 초과 시 오래된 건부터 제외(v0912)`() {
        val log = AnchorDiagnosticsLog(maxTraceLines = 50, maxDecisionRecords = 50, maxTotalChars = 2_000)
        for (i in 1..50) {
            log.recordDecision(sampleDecision(i, pkg = "com.example.very.long.package.name.app$i"))
            log.appendTrace("13:30:00.%03d".format(i), "pkg=com.example.app$i chosenAnchorX=800 post=(800,2024) btnBottom=${2000 + i}")
        }
        val out = log.render()
        assertTrue(out.length <= 2_000)
        assertTrue(out.contains("truncated older entries"))
    }
}
