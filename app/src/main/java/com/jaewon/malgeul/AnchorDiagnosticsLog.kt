package com.jaewon.malgeul

/**
 * 앵커 진단 로그 누적 버퍼 및 용량 안전 포맷터 (v0.9.12, 보드 137행).
 *
 * - trace 링 버퍼를 10건 → 50건으로 확대한다.
 * - 판정 상세(패키지명·폼 상태·계산 위치·실제 렌더링 위치)를 최근 50건 누적 보관해
 *   여러 앱을 오가는 한 세션을 덮는다.
 * - 각 trace 줄에 getLocationOnScreen 기반 실제 렌더링 위치(post)를 병기할 수 있다.
 * - Android Intent text/plain 공유 시 Binder 약 1MB 제한에 걸리지 않도록 총 문자 수
 *   상한(기본 25,000자)을 초과하면 오래된 건부터 제외한다.
 */
class AnchorDiagnosticsLog(
    private val maxTraceLines: Int = MAX_ANCHOR_TRACE_LINES,
    private val maxDecisionRecords: Int = MAX_DECISION_RECORDS,
    private val maxTotalChars: Int = MAX_TOTAL_CHARS
) {
    data class DecisionEntry(
        val timestamp: String,
        val packageName: String,
        val form: String,
        val fieldText: String,
        val barText: String,
        val sourceText: String,
        val verdict: String,
        val modeText: String,
        val computedX: Int?,
        val computedY: Int?,
        val isBar: Boolean,
        val fallback: Boolean,
        val viewText: String? = null,
        val postText: String? = null,
        val parents: List<String> = emptyList()
    )

    private val traceLines = ArrayDeque<String>()
    private val decisions = ArrayDeque<DecisionEntry>()
    private var droppedDecisions = 0
    private var droppedTraces = 0

    fun traceCount(): Int = traceLines.size
    fun decisionCount(): Int = decisions.size

    fun appendTrace(timestamp: String, entry: String) {
        if (traceLines.size >= maxTraceLines) {
            traceLines.removeFirst()
        }
        traceLines.addLast("$timestamp $entry")
    }

    /** 가장 최근 trace 줄에 실제 렌더링 위치(post)를 병기한다. */
    fun attachPostToLatestTrace(postSummary: String) {
        if (traceLines.isEmpty()) return
        val last = traceLines.removeLast()
        val updated = if (last.contains(" post=")) {
            last.replace(Regex(" post=.*$"), " $postSummary")
        } else {
            "$last $postSummary"
        }
        traceLines.addLast(updated)
    }

    fun recordDecision(entry: DecisionEntry) {
        if (decisions.size >= maxDecisionRecords) {
            decisions.removeFirst()
        }
        decisions.addLast(entry)
    }

    /** 가장 최근 판정 레코드의 실제 렌더링 위치(post)를 갱신한다. */
    fun updateLatestDecisionPost(postText: String) {
        if (decisions.isEmpty()) return
        val last = decisions.removeLast()
        decisions.addLast(last.copy(postText = postText))
    }

    fun render(maxChars: Int = maxTotalChars): String {
        val workingDecisions = decisions.toMutableList()
        val workingTraces = traceLines.toMutableList()
        var trimmedDecisions = 0
        var trimmedTraces = 0

        fun build(): String {
            val sb = StringBuilder()
            val latest = workingDecisions.lastOrNull()
            if (latest != null) {
                sb.append(latest.timestamp)
                if (latest.packageName.isNotEmpty() && latest.packageName != "-") {
                    sb.append(" · ").append(latest.packageName)
                }
                sb.append("\nfield: ").append(latest.fieldText)
                sb.append("\nbar: ").append(latest.barText)
                sb.append("\nsource: ").append(latest.sourceText)
                sb.append("\nverdict: ").append(latest.verdict)
                sb.append("\nmode: ").append(latest.modeText)
                if (latest.computedX != null && latest.computedY != null) {
                    sb.append(" · x=").append(latest.computedX).append(" y=").append(latest.computedY)
                }
                latest.viewText?.let { sb.append("\nview: ").append(it) }
                latest.postText?.let { sb.append("\npost: ").append(it) }
                if (latest.parents.isNotEmpty()) {
                    sb.append("\nparents:")
                    for (p in latest.parents) {
                        sb.append("\n  ").append(p)
                    }
                }
            }
            if (workingDecisions.isNotEmpty()) {
                sb.append("\ndecisions (recent ").append(workingDecisions.size).append("):")
                for (d in workingDecisions) {
                    sb.append("\n  ").append(d.timestamp)
                        .append(" pkg=").append(d.packageName.ifEmpty { "-" })
                        .append(" form=").append(d.form)
                        .append(" mode=").append(d.modeText)
                        .append(" x=").append(d.computedX ?: "-")
                        .append(" y=").append(d.computedY ?: "-")
                        .append(" isBar=").append(d.isBar)
                        .append(" fallback=").append(d.fallback)
                        .append(" source=").append(d.sourceText)
                    if (d.postText != null) {
                        sb.append(" post=[").append(d.postText).append(']')
                    }
                }
            }
            if (workingTraces.isNotEmpty()) {
                sb.append("\ntrace (recent ").append(workingTraces.size).append("):")
                for (line in workingTraces) {
                    sb.append("\n  ").append(line)
                }
            }
            if (trimmedDecisions > 0 || trimmedTraces > 0) {
                sb.append("\n(truncated older entries: decisions=")
                    .append(trimmedDecisions)
                    .append(", trace=")
                    .append(trimmedTraces)
                    .append(" to stay within ")
                    .append(maxChars)
                    .append(" chars)")
            }
            return sb.toString()
        }

        var text = build()
        while (text.length > maxChars && workingDecisions.size > 1) {
            workingDecisions.removeAt(0)
            trimmedDecisions++
            text = build()
        }
        while (text.length > maxChars && workingTraces.size > 1) {
            workingTraces.removeAt(0)
            trimmedTraces++
            text = build()
        }
        if (text.length > maxChars) {
            text = text.take(maxChars)
        }
        return text
    }

    companion object {
        const val MAX_ANCHOR_TRACE_LINES = 50
        const val MAX_DECISION_RECORDS = 50
        const val MAX_TOTAL_CHARS = 25_000
    }
}
